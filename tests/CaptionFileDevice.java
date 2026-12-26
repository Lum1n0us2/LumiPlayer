package kr.lumi.player;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.util.List;

import androidx.media3.common.text.Cue;

/** Run with Android app_process and the app APK on its classpath for real Media3 decoding. */
public final class CaptionFileDevice {
    private static void check(boolean valid,String message) {
        if(!valid)throw new AssertionError(message);
    }

    private static void sample(String name,String source,String expected,boolean warning) throws IOException {
        byte[] encoded=source.getBytes(Charset.forName(name.endsWith(".smi")?"x-windows-949":"UTF-8"));
        CaptionFile file=new CaptionFile(name,CaptionText.read(new ByteArrayInputStream(encoded)));
        check(file.timeline.getCues(999_000).isEmpty(),name+" early");
        List<Cue> cues=file.timeline.getCues(1_400_000);
        check(cues.size()==1 && expected.contentEquals(cues.get(0).text),name+" dialogue");
        check(file.timeline.getCues(3_001_000).isEmpty(),name+" late");
        check((file.warning!=null)==warning,name+" warning");
    }

    public static void main(String[] args) throws Exception {
        sample("여행.smi","<SAMI><BODY><SYNC Start=1000><P Class=KRCC>서울 힣<br>바다"
                +"<SYNC Start=3000><P Class=KRCC>&nbsp;</BODY></SAMI>","서울 힣\n바다",false);
        sample("여행.ko.srt","1\r\n00:00:01,000 --> 00:00:03,000\r\n첫 여행\r\n","첫 여행",false);
        sample("여행.en.vtt","WEBVTT\n\n00:01.000 --> 00:03.000\nSeaside\n","Seaside",false);
        sample("여행.vtt","WEBVTT\n\n00:01.000 --> 00:03.000 line:10%\n<i>바다</i>\n","바다",true);
        String header="[Script Info]\nScriptType: v4.00+\n[Events]\nFormat: Layer, Start, End, Style, Name, "
                +"MarginL, MarginR, MarginV, Effect, Text\nDialogue: 0,0:00:01.00,0:00:03.00,Default,,0,0,0,,";
        sample("여행.ass",header+"{\\k40}한국\\N여행\n","한국\n여행",true);
        sample("여행.ssa",header.replace("v4.00+","v4.00").replace("Layer","Marked")
                .replace("Dialogue: 0","Dialogue: Marked=0")+"여행\\N끝\n","여행\n끝",false);
        for(String suffix:new String[]{"srt","smi","vtt","ass","ssa","txt"}) {
            try {
                new CaptionFile("broken."+suffix,"invalid subtitle {\\k40}");
                throw new AssertionError("Invalid subtitle accepted "+suffix);
            } catch(IOException expected) {
                check(expected.getMessage().startsWith("자막"),suffix+" read error");
            }
        }
        check("en".equals(CaptionText.language("여행.mp4","여행.en.srt")),"English match");
        check("ko".equals(CaptionText.language("여행.mp4","여행.ko.srt")),"Korean match");
        check(CaptionText.language("여행.mp4","여행2.ko.srt")==null,"sibling prefix");
        check(CaptionFile.directoryInTree("primary:Movies/../Other","primary:Movies")==null,"traversal");
        check("primary:Movies".equals(CaptionFile.parentId("primary:Movies/여행.mp4")),"parent");
        check("primary:".equals(CaptionFile.parentId("primary:여행.srt")),"root");
        check("ABCD:Movies/Day".equals(CaptionFile.directoryInTree("abcd:Movies/Day","ABCD:Movies")),"grant");
        check(CaptionFile.directoryInTree("primary:Movies2","primary:Movies")==null,"prefix");
        check(CaptionFile.directoryInTree("ABCD:Movies","primary:Movies")==null,"volume");
        System.out.println("Android Media3 parsed CP949 SMI, UTF-8 SRT, VTT, ASS and SSA. Timing, warnings, errors and directory boundaries passed.");
    }
}
