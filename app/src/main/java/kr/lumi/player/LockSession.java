package kr.lumi.player;

/** Elapsed time includes screen-off sleep and is independent of wall-clock changes. */
final class LockSession {
    private volatile long deadline; // Closed at process start.
    void authorize() {deadline=-1;}
    void leave(int minutes,long now) {
        if(deadline<0)deadline=now+((minutes==1 || minutes==5)?60000L*minutes:0);
    }
    long remaining(long now) {
        long end=deadline;
        return end<0?-1:Math.max(0,end-now);
    }
}
