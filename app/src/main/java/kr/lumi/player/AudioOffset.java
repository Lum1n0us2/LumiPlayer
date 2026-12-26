package kr.lumi.player;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/** A signed offset in decoded media frames, before time stretching.
 * Positive offsets use a delay line. Negative offsets consume the head and
 * replace it with silence at the tail. Both preserve duration and the media clock. */
final class AudioOffset {
    // Use request identity as a stream boundary even when the next video has
    // precisely the same delay, format and timestamp as the previous video.
    static final class Request {
        final int milliseconds;
        Request(int milliseconds) {this.milliseconds=normalize(milliseconds);}
    }

    private final int sampleRate,frameBytes;
    private final byte silence;
    private final byte[] ring;
    private int cursor,skipFrames,tailFrames;
    private long endUs;

    static int normalize(int ms) {
        return Math.round(Math.max(-5000,Math.min(5000,ms))/100f)*100;
    }

    AudioOffset(int ms,int sampleRate,int frameBytes,boolean unsigned) {
        this.sampleRate=sampleRate;
        this.frameBytes=frameBytes;
        silence=unsigned?(byte)128:0;
        int frames=(int)Math.round(normalize(ms)*(double)sampleRate/1000);
        skipFrames=Math.max(0,-frames);
        ring=new byte[Math.max(0,frames)*frameBytes];
        if(unsigned)Arrays.fill(ring,silence);
    }

    private long us(int frames) {return frames*1_000_000L/sampleRate;}

    // Pass a view of the decoder buffer. Its contents may be read-only.
    long process(ByteBuffer input,long timeUs,ByteBuffer output) {
        int frames=input.remaining()/frameBytes;
        endUs=timeUs+us(frames);
        int skip=Math.min(skipFrames,frames);
        skipFrames-=skip;
        input.position(input.position()+skip*frameBytes);
        long start=timeUs-us(tailFrames);
        tailFrames+=skip;
        if(ring.length==0)output.put(input);
        else while(input.hasRemaining()) {
            int length=Math.min(input.remaining(),ring.length-cursor);
            output.put(ring,cursor,length);
            input.get(ring,cursor,length);
            cursor=(cursor+length)%ring.length;
        }
        return start;
    }

    boolean hasTail() {return tailFrames>0;}
    long tail(ByteBuffer output) {
        long start=endUs-us(tailFrames);
        int frames=Math.min(tailFrames,output.remaining()/frameBytes);
        for(int i=0;i<frames*frameBytes;i++)output.put(silence);
        tailFrames-=frames;
        return start;
    }

    static ByteBuffer buffer(int bytes) {
        return ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
    }
}
