package kr.lumi.player;

import java.util.Arrays;

/** One bounded sample window in presentation order, not decode order. All times are microseconds. */
final class FrameIndex {
    static final long UNKNOWN=-1, EDGE=-2;
    private static final long MATCH_US=1000;
    private final long[] times;
    private final int size;
    private final boolean first,last;

    static final class Step {
        final long timeUs;
        final boolean approximate;

        Step(long timeUs,boolean approximate) {
            this.timeUs=timeUs;
            this.approximate=approximate;
        }

        int seekMs(int currentMs) {
            // Media3 skips frames prior to its seek target. Never round a fractional
            // millisecond up. Allow for extractors differing by one microsecond.
            int ms=(int)Math.max(0,(timeUs-1)/1000);
            // A seek to the current playback millisecond can be a no-op even if
            // the paused surface still holds the preceding video frame.
            return ms>0 && ms==currentMs?ms-1:ms;
        }

        boolean matches(long displayedUs) {
            return displayedUs>=0 && Math.abs(displayedUs-timeUs)<=MATCH_US;
        }
    }

    FrameIndex(long[] samples,int count,boolean first,boolean last) {
        this.first=first;
        this.last=last;
        Arrays.sort(samples,0,count);
        int n=0;
        for(int i=0;i<count;i++) {
            long pts=samples[i];
            if(pts>=0 && (n==0 || samples[n-1]!=pts))samples[n++]=pts;
        }
        times=Arrays.copyOf(samples,n);
        size=n;
    }

    /** Null means the requested neighbor may be outside the indexed window. */
    Step adjacent(long positionUs,int direction,boolean rendered) {
        if(size==0 || positionUs<0 || (direction!=1 && direction!=-1))return null;
        if(!rendered && (positionUs<times[0] || positionUs>times[size-1]))return null;
        int index=Arrays.binarySearch(times,positionUs);
        if(index<0) {
            int after=-index-1;
            index=after-1;
            if(after<size && (index<0 || (rendered && times[after]-positionUs<positionUs-times[index])))
                index=after;
            if(index<0 || Math.abs(times[index]-positionUs)>MATCH_US && rendered)return null;
        }
        int target=index+direction;
        if(target<0)return first?new Step(EDGE,false):null;
        if(target>=size)return last?new Step(EDGE,false):null;
        // The first and last few packets of a partial GOP can still be out of order.
        if((!first && target==0) || (!last && target>=size-2))return null;
        return new Step(times[target],!rendered);
    }

    static Step estimate(long positionUs,int direction,float fps,int durationMs) {
        if(!Float.isFinite(fps) || fps<1 || fps>1000 || positionUs<0)return null;
        long time=positionUs+direction*Math.round(1_000_000d/fps);
        if(time<0 || durationMs>0 && time>=durationMs*1000L)return null;
        return new Step(time,true);
    }
}
