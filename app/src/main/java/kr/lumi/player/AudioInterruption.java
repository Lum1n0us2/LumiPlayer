package kr.lumi.player;

/** A single-use resume request for an opted-in, temporary loss of audio focus. */
final class AudioInterruption {
    private boolean pending,returned;

    boolean pending() {return pending;}

    boolean lost(boolean temporary,boolean enabled,boolean playing) {
        pending=temporary && enabled && (playing || pending);
        returned=false;
        return pending;
    }

    void gained() {returned=pending;}

    boolean resume(boolean canPlay) {
        if(!returned || !canPlay)return false;
        cancel();
        return true;
    }

    void cancel() {pending=returned=false;}
}
