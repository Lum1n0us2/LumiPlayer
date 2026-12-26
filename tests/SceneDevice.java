package kr.lumi.player;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Tracks;
import androidx.media3.exoplayer.ExoPlayer;

import java.lang.reflect.Proxy;

/** Run with app_process against the packaged Media3 classes, without keys or actual protected media. */
public final class SceneDevice {
    public static void main(String[] args) {
        Format video=new Format.Builder().setSampleMimeType("video/avc").setWidth(480).setHeight(270)
                .setContainerMimeType("video/mp4").setFrameRate(24).build();
        Format audio=new Format.Builder().setSampleMimeType("audio/mp4a-latm").build();
        Format[] active={video,audio};
        MediaItem source=MediaItem.fromUri("content://media/test");
        ExoPlayer output=(ExoPlayer)Proxy.newProxyInstance(ExoPlayer.class.getClassLoader(),
                new Class<?>[]{ExoPlayer.class},(proxy,m,a)->switch(m.getName()) {
                    case "getCurrentTracks" -> Tracks.EMPTY;
                    case "getCurrentMediaItem" -> source;
                    case "getVideoFormat" -> active[0];
                    case "getAudioFormat" -> active[1];
                    default -> throw new AssertionError(m.getName());
                });
        PlaybackInfo info=new PlaybackInfo();
        info.track("test.mp4",64000);
        if(info.protectedContent(output))throw new AssertionError("plain video");
        String unknown=info.describe(null,null,0);
        if(!unknown.contains("확인 불가"))throw new AssertionError(unknown);
        info.onVideoDecoderInitialized(null,"sample.avc",0,0);
        info.onAudioDecoderInitialized(null,"sample.aac",0,0);
        String details=info.describe(video,audio,1000);
        for(String expected:new String[]{"video/mp4","480 × 270","24.000","512 kbps","sample.avc","sample.aac","H.264","AAC"})
            if(!details.contains(expected))throw new AssertionError(details);
        info.onVideoDecoderReleased(null,"sample.avc");
        if(info.describe(video,audio,1000).contains("sample.avc"))throw new AssertionError("stale decoder");
        active[1]=audio.buildUpon().setCryptoType(C.CRYPTO_TYPE_FRAMEWORK).build();
        if(!info.protectedContent(output))throw new AssertionError("protected audio");
        active[1]=audio;
        active[0]=video.buildUpon().setCryptoType(C.CRYPTO_TYPE_FRAMEWORK).build();
        if(!info.protectedContent(output))throw new AssertionError("protected video");
        active[0]=video;
        info.onVideoDecoderInitialized(null,"sample.avc.secure",0,0);
        if(!info.protectedContent(output))throw new AssertionError("secure decoder");
        info.onVideoDecoderReleased(null,"sample.avc.secure");
        info.onDrmSessionAcquired(null,1);
        if(!info.protectedContent(output))throw new AssertionError("DRM session");
        System.out.println("G3 protected audio/video, secure decoder, DRM state and active playback info passed.");
    }
}
