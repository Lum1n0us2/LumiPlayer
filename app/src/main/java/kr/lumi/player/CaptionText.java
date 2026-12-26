package kr.lumi.player;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.MissingResourceException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Decode local text before handing UTF-8 to the Media3 subtitle parsers. */
final class CaptionText {
    private static final int MAX_BYTES=4*1024*1024;
    private static final Pattern SYNC=Pattern.compile("(?i)<sync\\b[^>]*?\\bstart\\s*=\\s*[\"']?(\\d{1,10})[^>]*>");
    private static final Pattern PARAGRAPH=Pattern.compile("(?i)<p\\b[^>]*>");
    private static final Pattern KOREAN=Pattern.compile("(?i)\\bclass\\s*=\\s*[\"']?(kr|ko|kor|korean)(cc|kr)?\\b");
    private static final Pattern TAG=Pattern.compile("<[^>]*>");
    private static final Pattern BREAK=Pattern.compile("(?i)<br\\s*/?\\s*>");
    private static final Pattern NBSP=Pattern.compile("(?i)&(?:nbsp|#160|#xa0);?|\u00a0");

    static String read(InputStream in) throws IOException {
        if(in==null)throw new IOException("자막 파일을 열 수 없습니다");
        ByteArrayOutputStream data=new ByteArrayOutputStream();
        byte[] chunk=new byte[8192];
        int count;
        while((count=in.read(chunk))!=-1) {
            if(data.size()+count>MAX_BYTES)throw new IOException("자막 파일은 4MiB까지 열 수 있습니다");
            data.write(chunk,0,count);
        }
        return decode(data.toByteArray()).replace("\r\n","\n").replace('\r','\n');
    }

    static String decode(byte[] data) throws IOException {
        if(data.length>=2 && ((data[0]==-1 && data[1]==-2) || (data[0]==-2 && data[1]==-1)))
            return new String(data,StandardCharsets.UTF_16);
        int offset=data.length>=3 && data[0]==-17 && data[1]==-69 && data[2]==-65?3:0;
        for(String name:new String[]{"UTF-8","x-windows-949","windows-949","MS949","EUC-KR"}) {
            if(!Charset.isSupported(name))continue;
            try {
                return Charset.forName(name).newDecoder().decode(ByteBuffer.wrap(data,offset,data.length-offset)).toString();
            } catch(CharacterCodingException ignored) {
                // Strict decoding avoids turning legacy Korean bytes into replacement characters.
            }
        }
        throw new IOException("자막의 문자 인코딩을 인식할 수 없습니다");
    }

    enum Format { SRT, SAMI, SSA, VTT }

    static Format format(String file) {
        if(file==null || file.lastIndexOf('.')<1)return null;
        return switch(file.substring(file.lastIndexOf('.')+1).toLowerCase(Locale.ROOT)) {
            case "srt" -> Format.SRT;
            case "smi","sami" -> Format.SAMI;
            case "ass","ssa" -> Format.SSA;
            case "vtt" -> Format.VTT;
            default -> null;
        };
    }

    // Keep language recognition strict: a second extension is not necessarily a language.
    private static final Pattern LANGUAGE=Pattern.compile("([A-Za-z]{2,3})(?:[-_][A-Za-z]{4})?(?:[-_](?:[A-Za-z]{2}|[0-9]{3}))?");
    private static final class Languages {
        static final Map<String,String> codes=new HashMap<>();
        static {
            codes.put("chi","zh");
            codes.put("ger","de");
            codes.put("fre","fr");
            for(String code:Locale.getISOLanguages()) {
                codes.put(code,code);
                try {codes.put(Locale.forLanguageTag(code).getISO3Language(),code);}
                catch(MissingResourceException ignored) { /* Two-letter codes are still valid. */ }
            }
        }
    }

    static String baseLanguage(String tag) {
        if(tag==null)return "";
        String code=Locale.forLanguageTag(tag.replace('_','-')).getLanguage();
        return Languages.codes.getOrDefault(code,code);
    }

    /** Null for unrelated files, empty for the exact stem, otherwise the base ISO language. */
    static String language(String video,String file) {
        if(video==null || format(file)==null)return null;
        int ext=video.lastIndexOf('.');
        String stem=Normalizer.normalize(ext>0?video.substring(0,ext):video,Normalizer.Form.NFC);
        String caption=Normalizer.normalize(file.substring(0,file.lastIndexOf('.')),Normalizer.Form.NFC);
        if(stem.isEmpty() || !caption.regionMatches(true,0,stem,0,stem.length()))return null;
        if(caption.length()==stem.length())return "";
        if(caption.charAt(stem.length())!='.')return null;
        Matcher match=LANGUAGE.matcher(caption.substring(stem.length()+1));
        return match.matches()?Languages.codes.get(match.group(1).toLowerCase(Locale.ROOT)):null;
    }

    static int priority(String video,String file) {
        return language(video,file)==null?-1:format(file).ordinal();
    }

    // CaptionSession deliberately uses the user's text appearance instead of embedded styling.
    private static final Pattern OVERRIDE=Pattern.compile("\\{\\s*\\\\");
    private static final Pattern HTML_EFFECT=Pattern.compile("(?i)<(?:font|b|i|u|s|ruby|rt|c|span|style)\\b|\\bstyle\\s*=");
    private static final Pattern SSA_EFFECT=Pattern.compile("(?im)^[ \\t]*Style[ \\t]*:");
    private static final Pattern VTT_EFFECT=Pattern.compile("(?im)^(?:STYLE|REGION)\\s*$|-->[^\\n]*\\b(?:align|position|line|size|vertical|region):");

    static String warning(Format format,String text) {
        boolean omitted=OVERRIDE.matcher(text).find() || HTML_EFFECT.matcher(text).find()
                || (format==Format.SSA && SSA_EFFECT.matcher(text).find())
                || (format==Format.VTT && VTT_EFFECT.matcher(text).find());
        return omitted?"지원하지 않는 자막 서식이나 효과는 생략합니다.":null;
    }

    // A blank SAMI SYNC ends the previous line. Prefer the Korean paragraph in bilingual files.
    static String samiToSrt(String source) {
        Matcher marker=SYNC.matcher(source);
        StringBuilder out=new StringBuilder();
        int body=-1,number=0;
        long start=0;
        while(marker.find()) {
            long next=Long.parseLong(marker.group(1));
            if(body>=0 && next>start && append(out,number+1,start,next,source.substring(body,marker.start())))number++;
            body=marker.end();
            start=next;
        }
        if(body>=0)append(out,number+1,start,start+5000,source.substring(body));
        return out.toString();
    }
    private static boolean append(StringBuilder out,int number,long start,long end,String fragment) {
        Matcher paragraphs=PARAGRAPH.matcher(fragment);
        while(paragraphs.find()) {
            if(KOREAN.matcher(paragraphs.group()).find()) {
                int first=paragraphs.end();
                fragment=fragment.substring(first,paragraphs.find()?paragraphs.start():fragment.length());
                break;
            }
        }
        String text=BREAK.matcher(fragment).replaceAll("\n");
        text=PARAGRAPH.matcher(text).replaceAll("\n");
        text=NBSP.matcher(TAG.matcher(text).replaceAll("")).replaceAll(" ").trim();
        if(text.isEmpty())return false;
        out.append(number).append('\n').append(stamp(start)).append(" --> ").append(stamp(end)).append('\n');
        for(String line:text.split("\n"))if(!line.trim().isEmpty())out.append(line.trim()).append('\n');
        out.append('\n');
        return true;
    }
    private static String stamp(long ms) {
        return String.format(Locale.ROOT,"%02d:%02d:%02d,%03d",ms/3600000,ms/60000%60,ms/1000%60,ms%1000);
    }
}
