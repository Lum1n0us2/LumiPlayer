package kr.lumi.player;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Random;

/** Compare every step with actual presentation timestamps (optional ffprobe .pts files). */
final class FrameChecks {
    public static void main(String[] args) throws Exception {
        for(int fps:new int[]{24,30,60}) {
            long[] samples=new long[fps*60];
            for(int i=0;i<samples.length;i++)samples[i]=i*1_000_000L/fps;
            roundTrip(samples);
        }
        roundTrip(new long[]{0,41667,58333,91000,141667,290000,316667,600000,1295000});
        for(String file:args)roundTrip(Files.readAllLines(Path.of(file)).stream().mapToLong(Long::parseLong).toArray());

        FrameClock clock=new FrameClock(true);
        assert clock.displayedUs(0)==FrameIndex.UNKNOWN;
        clock.onFrame(17_000,50);
        clock.onFrame(59_000,100);
        assert clock.firstUs()==17_000;
        assert clock.displayedUs(49)==FrameIndex.UNKNOWN;
        assert clock.displayedUs(50)==17_000 && clock.displayedUs(99)==17_000;
        assert clock.displayedUs(100)==59_000;
        clock.seeking();
        assert clock.displayedUs(101)==FrameIndex.UNKNOWN;
        clock.onFrame(900_000,Long.MIN_VALUE+1);
        assert clock.displayedUs(102)==900_000 && clock.firstUs()==17_000;
        for(int i=0;i<100;i++)clock.onFrame(i*20_000L,1000L+i*10);
        assert clock.displayedUs(1975)==97*20_000L;
        FrameClock resumed=new FrameClock(false);
        resumed.onFrame(180_000_000,0);
        assert resumed.firstUs()==FrameIndex.UNKNOWN;

        FrameIndex partial=new FrameIndex(new long[]{50_000,90_000,120_000,190_000},4,false,false);
        assert partial.adjacent(50_000,-1,true)==null && partial.adjacent(190_000,1,true)==null;
        assert partial.adjacent(75_000,1,true)==null;
        assert partial.adjacent(55_000_000,-1,false)==null;
        assert partial.adjacent(51_000,1,false).approximate;
        assert FrameIndex.estimate(150_000,1,30f,1000).approximate;
        assert FrameIndex.estimate(0,-1,25f,1000)==null;
        assert FrameIndex.estimate(990_000,1,30f,1000)==null;
        assert FrameIndex.estimate(100,1,Float.NaN,1000)==null;
        System.out.println("Frame clock scheduling, seeking, VFR, B-frame order and drift checks passed.");
    }

    private static void roundTrip(long[] reference) {
        long[] decodeOrder=Arrays.copyOf(reference,reference.length+1);
        decodeOrder[reference.length]=reference[reference.length/2];
        Random random=new Random(10);
        for(int i=decodeOrder.length-1;i>0;i--) {
            int j=random.nextInt(i+1);
            long old=decodeOrder[i];
            decodeOrder[i]=decodeOrder[j];
            decodeOrder[j]=old;
        }
        FrameIndex index=new FrameIndex(decodeOrder,decodeOrder.length,true,true);
        for(int direction:new int[]{1,-1}) {
            int first=direction>0?0:reference.length-1;
            long displayed=reference[first];
            for(int i=first+direction;i>=0 && i<reference.length;i+=direction) {
                FrameIndex.Step step=index.adjacent(displayed,direction,true);
                assert step!=null && !step.approximate && step.timeUs==reference[i];
                int target=step.seekMs((int)(displayed/1000));
                assert target*1000L<=reference[i] && (i==0 || target*1000L>reference[i-1]);
                // Decoder timestamps can differ by a microsecond across containers.
                displayed=reference[i]+(i%2);
                assert step.matches(displayed);
            }
            assert index.adjacent(displayed,direction,true).timeUs==FrameIndex.EDGE;
        }
    }
}
