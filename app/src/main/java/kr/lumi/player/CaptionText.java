package kr.lumi.player;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.Locale;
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

    static int priority(String video,String file) {
        if(video==null || file==null)return -1;
        int ext=video.lastIndexOf('.'),dot=file.lastIndexOf('.');
        if(dot<1)return -1;
        int rank=switch(file.substring(dot+1).toLowerCase(Locale.ROOT)) {
            case "srt" -> 0;
            case "smi","sami" -> 1;
            case "ass","ssa" -> 2;
            default -> -1;
        };
        if(rank<0)return -1;
        String stem=Normalizer.normalize(ext>0?video.substring(0,ext):video,Normalizer.Form.NFC);
        String caption=Normalizer.normalize(file.substring(0,dot),Normalizer.Form.NFC);
        return caption.equalsIgnoreCase(stem)?rank:-1;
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
