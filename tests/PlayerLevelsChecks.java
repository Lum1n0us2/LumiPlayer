package kr.lumi.player;

/** Vertical distance is measured from the first touch as a fraction of the player height. */
public final class PlayerLevelsChecks {
    private static void check(double start,double rise,double expected) {
        double actual=PlayerLevels.level(start,rise);
        assert Math.abs(actual-expected)<.0001:actual+" vs "+expected;
    }
    public static void main(String[] args) {
        check(.24,0,.24);
        check(.24,.15,.49);
        check(.75,-.15,.50);
        check(0,.60,1);
        check(1,-.60,0);
        check(.24,-.9,0);
        check(.75,.9,1);
        System.out.println("Player level sensitivity and bounds passed.");
    }
}
