package kr.lumi.player;

/** Media3 schedules several frames ahead. Select the most recent frame actually due for display. */
final class FrameClock {
    private final long[] timestamps=new long[16],releaseTimes=new long[16];
    private long first=FrameIndex.UNKNOWN;
    private boolean fromStart;
    private int count,head;

    FrameClock(boolean fromStart) {this.fromStart=fromStart;}

    synchronized void onFrame(long ptsUs,long releaseNs) {
        if(ptsUs<0)return;
        if(fromStart && first<0)first=ptsUs;
        timestamps[head]=ptsUs;
        releaseTimes[head]=releaseNs;
        head=(head+1)%timestamps.length;
        count=Math.min(count+1,timestamps.length);
    }

    synchronized long firstUs() {return first;}

    synchronized long displayedUs(long nowNs) {
        for(int i=1;i<=count;i++) {
            int p=(head+timestamps.length-i)%timestamps.length;
            if(releaseTimes[p]<=nowNs)return timestamps[p];
        }
        return FrameIndex.UNKNOWN;
    }

    synchronized void seeking() {
        head=count=0;
        fromStart=false;
    }
}
