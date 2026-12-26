package kr.lumi.player;

/** Horizontal motion is integrated at the current precision, so a vertical move never jumps. */
final class FineSeek {
    private final int duration;
    private final double rate,startY,density;
    private double lastX,time;
    private int divisor=1;

    FineSeek(int duration,int width,float density,float x,float y) {
        this.duration=Math.max(0,duration);
        rate=(double)this.duration/Math.max(1,width);
        this.density=Math.max(.1,density);
        lastX=x;
        startY=y;
        time=clamp(x*rate);
    }
    private double clamp(double value) {return Math.max(0,Math.min(duration,value));}
    int move(float x,float y) {
        double rise=(startY-y)/density;
        divisor=rise>=120?100:rise>=80?10:rise>=40?4:1;
        time=clamp(time+(x-lastX)*rate/divisor);
        lastX=x;
        return (int)Math.round(time);
    }
    int divisor() {return divisor;}
}
