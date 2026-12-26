package kr.lumi.player;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/** Run on the JVM with assertions enabled. */
public final class CaptionTextChecks {
    public static void main(String[] args) throws Exception {
        for(String encoding:new String[]{"UTF-8","UTF-16","EUC-KR","x-windows-949"}) {
            String raw="자막\r\n두 번째 줄";
            byte[] data=raw.getBytes(Charset.forName(encoding));
            assert CaptionText.read(new ByteArrayInputStream(data)).equals("자막\n두 번째 줄"):encoding;
        }
        String extended="똠방각하 힣";
        assert CaptionText.decode(extended.getBytes("x-windows-949")).equals(extended);
        assert CaptionText.decode("\ufeff가나다".getBytes(StandardCharsets.UTF_8)).equals("가나다");
        try {
            CaptionText.read(new ByteArrayInputStream(new byte[4194305]));
            throw new AssertionError("Oversized subtitle accepted");
        } catch(IOException expected) {assert expected.getMessage().contains("4MiB");}
        String sami="<SAMI><BODY>\n<SYNC Start=900><P Class=ENCC>Hello<P Class=KRCC>안녕<br />하세요\n"
                +"<sync start='3100'><p class=krcc>&nbsp;<p class=encc>English only"
                +"<SYNC START=\"63017\"><P Class=KRCC><font color='red'>다음 자막</font></BODY></SAMI>";
        String parsed=CaptionText.samiToSrt(sami);
        assert parsed.equals("1\n00:00:00,900 --> 00:00:03,100\n안녕\n하세요\n\n"
                +"2\n00:01:03,017 --> 00:01:08,017\n다음 자막\n\n"):parsed;
        assert CaptionText.samiToSrt("<SYNC Start=0>&nbsp;").isEmpty();
        assert CaptionText.samiToSrt("no sync here").isEmpty();
        assert CaptionText.priority("ep.01.mkv","EP.01.SRT")==0;
        assert CaptionText.priority("여름.mp4","여름.smi")==1;
        String decomposed=java.text.Normalizer.normalize("여름",java.text.Normalizer.Form.NFD);
        assert CaptionText.priority("여름.mp4",decomposed+".srt")==0;
        assert CaptionText.priority(decomposed+".mkv","여름.ASS")==2;
        assert CaptionText.priority("여름2.mp4",decomposed+".srt")==-1;
        assert CaptionText.priority("movie.mov","movie.ass")==2;
        assert CaptionText.priority("movie.mp4","movie.mp4.srt")==-1;
        assert CaptionText.priority("movie.mp4","movie.jpg")==-1;
        assert CaptionText.priority("movie.mp4","other.srt")==-1;
        assert "ko".equals(CaptionText.language("여행.mp4","여행.ko.srt"));
        assert "en".equals(CaptionText.language("여행.mp4","여행.EN.SRT"));
        assert "en".equals(CaptionText.language("여행.mp4","여행.eng.srt"));
        assert "ko".equals(CaptionText.language("여행.mp4","여행.ko-KR.ssa"));
        assert "en".equals(CaptionText.language("여행.1.mp4","여행.1.en_US.VTT"));
        assert "".equals(CaptionText.language("여행.mp4","여행.smi"));
        assert "".equals(CaptionText.language("여행.en.mp4","여행.en.srt"));
        assert "ko".equals(CaptionText.language("여름.mp4",decomposed+".ko.srt"));
        for(String other:new String[]{"여행2.ko.srt","여행2.smi","여행사.en.ass","여행.ko2.ssa",
                "여행.mp4.vtt","여행.en.bak.srt","여행.01.srt","여행.srt.bak","여행..ssa"})
            assert CaptionText.language("여행.mp4",other)==null:other;
        assert CaptionText.language("여행2.mp4","여행.en.srt")==null;
        assert CaptionText.format("a.srt")==CaptionText.Format.SRT;
        assert CaptionText.format("a.sami")==CaptionText.Format.SAMI;
        assert CaptionText.format("a.ass")==CaptionText.Format.SSA;
        assert CaptionText.format("a.SSA")==CaptionText.Format.SSA;
        assert CaptionText.format("a.VTT")==CaptionText.Format.VTT;
        assert CaptionText.format("a.txt")==null;
        assert CaptionText.warning(CaptionText.Format.SRT,"1\n00:00:00,000 --> 00:00:01,000\n안녕")==null;
        assert CaptionText.warning(CaptionText.Format.SAMI,"<SYNC Start=0><P Class=KRCC>첫<br>줄")==null;
        assert CaptionText.warning(CaptionText.Format.SSA,"Dialogue: {\\k40}한글")!=null;
        assert CaptionText.warning(CaptionText.Format.VTT,"WEBVTT\n\n00:01.000 --> 00:03.000 line:15%\n한글")!=null;
        assert CaptionText.warning(CaptionText.Format.SRT,"<i>강조</i>")!=null;
        System.out.println("Subtitle decoding, timing, exact filenames, language tags and effects passed.");
    }
}
