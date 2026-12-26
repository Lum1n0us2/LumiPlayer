package kr.lumi.player;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.Util;
import androidx.media3.exoplayer.audio.AudioOffloadSupport;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.ForwardingAudioSink;

import java.nio.ByteBuffer;

/** Wrap the decoded PCM boundary, upstream of Media3's playback-speed processor.
 * A rate change drains that processor but does not restart this delay line.
 * A seek flushes the sink and starts a new line with no pre-seek samples. */
@androidx.annotation.OptIn(markerClass=androidx.media3.common.util.UnstableApi.class)
final class OffsetAudioSink extends ForwardingAudioSink {
    private final CaptionRenderers settings;
    private Format format;
    private AudioOffset offset;
    private ByteBuffer output;
    private boolean pending,directPending;
    private long timestamp;
    private AudioOffset.Request request;
    volatile boolean encoded;

    OffsetAudioSink(AudioSink sink,CaptionRenderers settings) {
        super(sink);
        this.settings=settings;
    }

    // Encoded passthrough and offload bypass PCM. Keep them available for unadjusted files.
    @Override public boolean supportsFormat(Format f) {
        return (settings.audioOffset.milliseconds==0 || MimeTypes.AUDIO_RAW.equals(f.sampleMimeType)) && super.supportsFormat(f);
    }
    @Override public int getFormatSupport(Format f) {
        if(settings.audioOffset.milliseconds!=0 && !MimeTypes.AUDIO_RAW.equals(f.sampleMimeType))return SINK_FORMAT_UNSUPPORTED;
        return super.getFormatSupport(f);
    }
    @Override public AudioOffloadSupport getFormatOffloadSupport(Format f) {
        return settings.audioOffset.milliseconds!=0?AudioOffloadSupport.DEFAULT_UNSUPPORTED:super.getFormatOffloadSupport(f);
    }

    @Override public void configure(Format f,int bufferBytes,int[] channels) throws ConfigurationException {
        super.configure(f,bufferBytes,channels);
        format=f;
        encoded=!MimeTypes.AUDIO_RAW.equals(f.sampleMimeType);
        clear();
    }

    private void clear() {
        request=settings.audioOffset;
        offset=null;
        pending=directPending=false;
    }

    @Override public void flush() {
        super.flush();
        clear();
    }

    @Override public void reset() {
        super.reset();
        clear();
        format=null;
        output=null;
        encoded=false;
    }

    private void allocate(int size) {
        if(output==null || output.capacity()<size)output=AudioOffset.buffer(size);
        output.clear();
    }

    @Override public boolean handleBuffer(ByteBuffer input,long pts,int count)
            throws InitializationException,WriteException {
        if(!pending) {
            // If Media3 coalesces a seek, pick up changes at the next complete
            // input buffer. Never swap the buffer on a partial direct write.
            if(!directPending && request!=settings.audioOffset)clear();
            if(request.milliseconds==0 || encoded || format==null || !input.hasRemaining()) {
                directPending=!super.handleBuffer(input,pts,count);
                return !directPending;
            }
            int stride=Util.getPcmFrameSize(format.pcmEncoding,format.channelCount);
            if(offset==null)offset=new AudioOffset(request.milliseconds,format.sampleRate,stride,
                    format.pcmEncoding==C.ENCODING_PCM_8BIT);
            allocate(input.remaining());
            timestamp=offset.process(input.duplicate(),pts,output);
            output.flip();
            pending=output.hasRemaining();
        }
        // Backpressure: the sink requires the exact same ByteBuffer on the next call.
        if(pending && !super.handleBuffer(output,timestamp,count))return false;
        input.position(input.limit());
        pending=false;
        return true;
    }

    @Override public void playToEndOfStream() throws WriteException {
        while(offset!=null && (pending || offset.hasTail())) {
            if(!pending) {
                allocate(32768);
                timestamp=offset.tail(output);
                output.flip();
                pending=true;
            }
            try {
                if(!super.handleBuffer(output,timestamp,1))return;
            } catch(InitializationException failure) {
                WriteException error=new WriteException(android.media.AudioTrack.ERROR,format,false);
                error.initCause(failure);
                throw error;
            }
            pending=false;
        }
        super.playToEndOfStream();
    }

    @Override public boolean isEnded() {
        return !pending && (offset==null || !offset.hasTail()) && super.isEnded();
    }
}
