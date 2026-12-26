package kr.lumi.player;

import android.content.Context;
import android.os.Looper;

import androidx.media3.common.Format;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlaybackException;
import androidx.media3.exoplayer.ForwardingRenderer;
import androidx.media3.exoplayer.Renderer;
import androidx.media3.exoplayer.RendererConfiguration;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.SampleStream;
import androidx.media3.exoplayer.text.TextOutput;
import androidx.media3.exoplayer.text.TextRenderer;

import java.util.ArrayList;

/** Shift only the embedded text renderer's clock. Audio and video keep their timestamps. */
@androidx.annotation.OptIn(markerClass=androidx.media3.common.util.UnstableApi.class)
final class CaptionRenderers extends DefaultRenderersFactory {
    volatile long delayUs,durationUs;

    CaptionRenderers(Context context) {super(context);}

    @Override protected void buildTextRenderers(Context context,TextOutput output,Looper looper,
                                                int extensionMode,ArrayList<Renderer> out) {
        TextRenderer text=new TextRenderer(output,looper);
        out.add(new ForwardingRenderer(text) {
            private long originUs;
            @Override public void enable(RendererConfiguration config,Format[] formats,SampleStream stream,
                    long positionUs,boolean joining,boolean mayRender,long startUs,long offsetUs,
                    MediaSource.MediaPeriodId period) throws ExoPlaybackException {
                originUs=offsetUs;
                super.enable(config,formats,stream,positionUs,joining,mayRender,startUs,offsetUs,period);
            }
            @Override public void render(long positionUs,long elapsedUs) throws ExoPlaybackException {
                long now=positionUs-delayUs;
                // A delayed final caption must not extend playback beyond the file.
                if(isCurrentStreamFinal() && durationUs>0 && positionUs-originUs>=durationUs)
                    text.setFinalStreamEndPositionUs(now);
                super.render(now,elapsedUs);
            }
        });
    }
}
