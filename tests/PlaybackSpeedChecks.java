package kr.lumi.player;

final class PlaybackSpeedChecks {
    public static void main(String[] args) {
        float[] actual={1.25f};
        PlaybackSpeed.Setter player=rate->{
            actual[0]=rate;
            if(rate==3.5f)throw new IllegalArgumentException();
            if(rate==3f)throw new IllegalStateException();
            if(rate==2.75f)actual[0]=2f;
            return actual[0];
        };
        for(float unsupported:new float[]{0f,.2f,4.1f,Float.NaN,Float.POSITIVE_INFINITY,3.5f,3f,2.75f}) {
            assert !PlaybackSpeed.apply(1.25f,unsupported,player);
            assert actual[0]==1.25f;
        }
        assert PlaybackSpeed.apply(1.25f,.25f,player) && actual[0]==.25f;
        assert PlaybackSpeed.apply(.25f,4f,player) && actual[0]==4f;
        System.out.println("Playback speed boundaries, clamping and rollback passed.");
    }
}
