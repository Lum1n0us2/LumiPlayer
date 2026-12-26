package kr.lumi.player;

/** Playback eligibility and interruption sequences without device clocks or audio hardware. */
final class PlaybackGuardChecks {
    public static void main(String[] args) {
        PlaybackProgress progress=new PlaybackProgress();
        assert progress.checkpoint(0,false)<0; // Closed immediately, before preparation.
        assert !progress.observe(true,false);
        assert progress.checkpoint(0,false)<0; // Decoder failed, no output yet.
        assert progress.checkpoint(0,true)<0; // An empty stream cannot mark an item complete.
        assert progress.observe(true,true);
        assert progress.checkpoint(600_000,false)==600_000;
        assert progress.checkpoint(0,false)==0 && progress.started(); // Rewound, still in progress.
        assert progress.checkpoint(620_000,true)==0;
        progress.reset();
        assert !progress.observe(false,true); // Rendering a paused frame alone is insufficient.
        assert progress.checkpoint(600_000,false)<0;
        assert progress.observe(true,false);
        assert !progress.observe(true,true); // Rotation must not start a new session.
        assert progress.checkpoint(600_321,false)==600_321;
        assert PlaybackProgress.interval(1)>=4800;
        for(float speed:new float[]{.25f,.5f,1f,1.25f,1.5f,1.75f,2f,2.5f,3f,3.75f,4f}) {
            int delay=PlaybackProgress.interval(speed);
            assert delay>0 && delay<=5000 && (delay+100)*speed<=5000;
        }

        AudioInterruption focus=new AudioInterruption();
        assert !focus.lost(true,false,true); // Opt-in defaults to off.
        focus.gained();
        assert !focus.resume(true);
        assert !focus.lost(true,true,false); // Already manually paused.
        assert focus.lost(true,true,true);
        assert !focus.resume(true); // Activity became visible before audio focus returned.
        assert focus.lost(true,true,false); // Repeated transient loss while paused.
        focus.gained();
        assert !focus.resume(false) && focus.pending(); // Still off screen without background audio.
        assert focus.resume(true);
        focus.gained();
        assert !focus.resume(true); // A second gain cannot restart playback.
        assert focus.lost(true,true,true);
        focus.cancel(); // User manually paused during a call or disconnected headphones.
        focus.gained();
        assert !focus.resume(true);
        assert focus.lost(true,true,true);
        assert !focus.lost(false,true,false); // Permanent loss overrides a pending restart.
        focus.gained();
        assert !focus.resume(true);
        System.out.println("First output, rewind, checkpoints, transient focus and cancellation passed.");
    }
}
