package kr.lumi.player;

import java.nio.ByteBuffer;
import java.util.Random;

/** Decoded media clock invariants with variable block sizes, including seek and tail boundaries. */
final class AudioOffsetChecks {
    private static final Random RANDOM=new Random(317);
    private static final long START_US=94_300_000;
    private static long micros(int frames,int rate) {return frames*1_000_000L/rate;}

    private static void check(int ms,int rate,int stride,int length,boolean unsigned) {
        int count=length*stride;
        byte[] data=new byte[count];
        RANDOM.nextBytes(data);
        AudioOffset effect=new AudioOffset(ms,rate,stride,unsigned);
        ByteBuffer dst=AudioOffset.buffer(count);
        for(int pos=0;pos<length;) {
            int n=Math.min(1+RANDOM.nextInt(2513),length-pos);
            int initial=dst.position();
            long pts=effect.process(ByteBuffer.wrap(data,pos*stride,n*stride).asReadOnlyBuffer(),
                    START_US+micros(pos,rate),dst);
            if(dst.position()!=initial)assert Math.abs(pts-START_US-micros(initial/stride,rate))<=1;
            pos+=n;
        }
        while(effect.hasTail()) {
            int initial=dst.position();
            dst.limit(Math.min(count,initial+73*stride));
            long pts=effect.tail(dst);
            assert Math.abs(pts-START_US-micros(initial/stride,rate))<=2;
            assert dst.position()>initial;
        }
        assert dst.position()==count;
        int offset=Math.round(ms*rate/1000f)*stride;
        for(int i=0;i<count;i++) {
            int j=i-offset;
            byte expected=j>=0 && j<count?data[j]:unsigned?(byte)128:0;
            assert dst.get(i)==expected:"unexpected frame "+i/stride+" at "+ms+"ms";
        }
    }

    public static void main(String[] args) {
        assert AudioOffset.normalize(8999)==5000 && AudioOffset.normalize(-5555)==-5000;
        assert AudioOffset.normalize(279)==300 && AudioOffset.normalize(-295)==-300;
        for(int ms:new int[]{0,-100,100,300,-300,5000,-5000}) {
            check(ms,48000,4,314159,false); // Stereo 16-bit
            check(ms,44100,18,231141,false); // 6-channel 24-bit
            check(ms,8000,1,7561,true); // Unsigned 8-bit silence is 128
            check(ms,48000,4,480,false); // Near end of file following a seek
        }
        // A new timeline starts clean, even for two equal formats with the same delay.
        for(int i=0;i<3;i++)check(300,48000,4,21556,false);
        System.out.println("PCM delay, advance, seek restart, frame timestamps and duration passed.");
    }
}
