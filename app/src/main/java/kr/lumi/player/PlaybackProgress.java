package kr.lumi.player;

/** Per-item history gate. A prepared player can show a paused preview or fail before rendering. */
final class PlaybackProgress {
    private boolean output,started;

    void reset() {
        output=started=false;
    }

    boolean started() {return started;}

    // Media3 can deliver the first frame either before or after playback starts.
    boolean observe(boolean playing,boolean rendered) {
        output|=rendered;
        if(started || !playing || !output)return false;
        started=true;
        return true;
    }

    // A negative value means preserve the previous entry, including any valid resume point.
    int checkpoint(int position,boolean ended) {
        return !started?-1:ended?0:position;
    }

    static int interval(float speed) {
        // Reserve 100 ms for handler and disk latency within the five-second budget.
        return (int)(5000/Math.max(1f,speed))-100;
    }
}
