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
        System.out.println("Korean encodings, SAMI timing, blank cues, size limits and sibling matches passed.");
    }
}
