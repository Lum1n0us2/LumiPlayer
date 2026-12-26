package kr.lumi.player;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Tracks;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.analytics.AnalyticsListener;

import java.util.Locale;

/** Renderer-reported decoders, not device codec candidates or filename guesses. */
@androidx.annotation.OptIn(markerClass=androidx.media3.common.util.UnstableApi.class)
final class PlaybackInfo implements AnalyticsListener {
    private static final String UNKNOWN="확인 불가";
    private String videoDecoder,audioDecoder;
    private boolean drm;
    private String extension;
    private long bytes;

    void track(String name,long bytes) {
        drm=false;
        this.bytes=bytes;
        int dot=name==null?-1:name.lastIndexOf('.');
        String suffix=dot<0?"":name.substring(dot+1);
        extension=suffix.matches("[A-Za-z0-9]{1,10}")?suffix.toUpperCase(Locale.ROOT):null;
        // Decoder reuse doesn't necessarily produce another initialized callback.
        // Keep the active name until the corresponding release event.
    }

    @Override public void onVideoDecoderInitialized(EventTime event,String name,long timestamp,long elapsed) {
        videoDecoder=name;
    }
    @Override public void onAudioDecoderInitialized(EventTime event,String name,long timestamp,long elapsed) {
        audioDecoder=name;
    }
    @Override public void onVideoDecoderReleased(EventTime event,String name) {
        if(name.equals(videoDecoder))videoDecoder=null;
    }
    @Override public void onAudioDecoderReleased(EventTime event,String name) {
        if(name.equals(audioDecoder))audioDecoder=null;
    }
    @Override public void onDrmSessionAcquired(EventTime event,int state) {drm=true;}

    static boolean protectedFormat(Format f) {
        return f!=null && (f.drmInitData!=null || f.cryptoType!=C.CRYPTO_TYPE_NONE);
    }
    boolean protectedContent(ExoPlayer player) {
        if(drm || player.getVideoFormat()==null || protectedFormat(player.getVideoFormat())
                || protectedFormat(player.getAudioFormat()) || (videoDecoder!=null &&
                videoDecoder.toLowerCase(Locale.ROOT).endsWith(".secure")))return true;
        MediaItem item=player.getCurrentMediaItem();
        if(item==null || item.localConfiguration!=null && item.localConfiguration.drmConfiguration!=null)return true;
        for(Tracks.Group group:player.getCurrentTracks().getGroups())
            for(int i=0;i<group.length;i++)if(protectedFormat(group.getTrackFormat(i)))return true;
        return false;
    }

    private static String value(String text) {return text==null || text.isEmpty()?UNKNOWN:text;}
    private static String codec(Format f) {
        if(f==null)return UNKNOWN;
        String mime=f.sampleMimeType;
        if(mime==null || mime.isEmpty())return value(f.codecs);
        String label=switch(mime) {
            case "video/avc" -> "H.264 (AVC)";
            case "video/hevc" -> "H.265 (HEVC)";
            case "video/av01" -> "AV1";
            case "video/x-vnd.on2.vp9" -> "VP9";
            case "video/x-vnd.on2.vp8" -> "VP8";
            case "audio/mp4a-latm" -> "AAC";
            case "audio/mpeg" -> "MP3";
            default -> mime;
        };
        return f.codecs==null || f.codecs.isEmpty()?label:label+" · "+f.codecs;
    }
    private static String rate(long bps) {
        return bps<=0?UNKNOWN:String.format(Locale.KOREA,"%,d kbps",Math.round(bps/1000d));
    }

    String describe(Format video,Format audio,int durationMs) {
        String container=video==null?null:video.containerMimeType;
        if(container==null && audio!=null)container=audio.containerMimeType;
        if(container==null && extension!=null)container=extension+" (확장자)";
        String size=video!=null && video.width>0 && video.height>0?video.width+" × "+video.height:UNKNOWN;
        String fps=video!=null && video.frameRate>0 && Float.isFinite(video.frameRate)
                ?String.format(Locale.KOREA,"%.3f fps",video.frameRate):UNKNOWN;
        String bitrate=durationMs>0 && bytes>0?rate(Math.round(8000d*bytes/durationMs))+" (파일 평균)"
                :video!=null && video.bitrate>0?rate(video.bitrate)+" (영상)":UNKNOWN;
        return "파일 형식   "+value(container)
                +"\n해상도   "+size+"\n프레임률   "+fps+"\n비트레이트   "+bitrate
                +"\n\n영상 코덱   "+codec(video)+"\n영상 디코더   "+value(video==null?null:videoDecoder)
                +"\n\n음성 코덱   "+codec(audio)+"\n음성 디코더   "+value(audio==null?null:audioDecoder);
    }
}
