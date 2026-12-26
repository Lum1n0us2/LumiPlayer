package kr.lumi.player;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.Tracks;
import androidx.media3.exoplayer.audio.AudioSink;

import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Android app_process test with Media3 and a sink that accepts only partial writes. */
public final class AudioOffsetDevice {
    private final List<Short> samples=new ArrayList<>();
    private ByteBuffer pending;
    private long timestamp;
    private final AudioSink output=(AudioSink)Proxy.newProxyInstance(
            AudioSink.class.getClassLoader(),new Class<?>[]{AudioSink.class},(proxy,method,args)->{
                switch(method.getName()) {
                    case "handleBuffer":
                        ByteBuffer b=(ByteBuffer)args[0];
                        if(pending==null) {
                            timestamp=(Long)args[1];
                            check(timestamp==samples.size()*1000L,"PTS "+timestamp);
                            pending=b;
                        } else check(b==pending && timestamp==(Long)args[1],"buffer identity on retry");
                        for(int i=0;i<47 && b.hasRemaining();i++)samples.add(b.getShort());
                        if(b.hasRemaining())return false;
                        pending=null;
                        return true;
                    case "isEnded":return pending==null;
                    case "flush":samples.clear();pending=null;return null;
                    default:return null;
                }
            });

    private static void check(boolean ok,String why) {
        if(!ok)throw new AssertionError(why);
    }

    private void verify() throws Exception {
        CaptionRenderers settings=new CaptionRenderers(null);
        settings.delayUs=720_000;
        OffsetAudioSink sink=new OffsetAudioSink(output,settings);
        Format pcm=new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
                .setPcmEncoding(C.ENCODING_PCM_16BIT).setSampleRate(1000).setChannelCount(1).build();
        sink.configure(pcm,0,null);
        for(int delay:new int[]{300,300,-300,-5000,5000,0}) {
            settings.audioOffset=new AudioOffset.Request(delay);
            sink.flush();
            for(int i=0;i<10;i++) {
                ByteBuffer block=AudioOffset.buffer(200);
                for(int n=1;n<=100;n++)block.putShort((short)(100*i+n));
                block.flip();
                int tries=0;
                while(!sink.handleBuffer(block,i*100000L,1))check(++tries<10,"write stalled");
                if(i==3)sink.setPlaybackParameters(new PlaybackParameters(2f));
                if(i==4){sink.pause();sink.play();}
                if(i==7)sink.setPlaybackParameters(new PlaybackParameters(.5f));
            }
            for(int i=0;i<80;i++){sink.playToEndOfStream();if(sink.isEnded())break;}
            check(sink.isEnded() && samples.size()==1000,"timeline size "+samples.size());
            for(int i=0;i<1000;i++) {
                int original=i-delay;
                check(samples.get(i)==(original<0 || original>=1000?0:original+1),"delay "+delay+" at "+i);
            }
            check(settings.delayUs==720_000,"subtitle delay changed");
        }
    }

    private static Tracks.Group audio(Format f) {
        return new Tracks.Group(new TrackGroup(f),false,new int[]{C.FORMAT_HANDLED},new boolean[]{false});
    }
    public static void main(String[] args) throws Exception {
        new AudioOffsetDevice().verify();
        Format selected=new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC)
                .setId("a").setLanguage("ko").setLabel("해설").setChannelCount(6).build();
        Tracks choices=new Tracks(Arrays.asList(
                audio(selected.buildUpon().setChannelCount(2).build()),
                audio(new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).setLanguage("ko").setChannelCount(6).setLabel("영화").build()),
                audio(selected.buildUpon().setLanguage("en").build()),
                audio(selected.buildUpon().setId("b").build())));
        TrackSelectionOverride chosen=AudioChoice.resolve(AudioChoice.serialize(selected),choices);
        check(chosen!=null && "b".equals(chosen.mediaTrackGroup.getFormat(0).id),"metadata restore");
        check(AudioChoice.resolve("invalid",choices)==null,"corrupt metadata");
        System.out.println("Media3 audio offset, backpressure, seek, speed, pause, tail and audio selection passed.");
    }
}
