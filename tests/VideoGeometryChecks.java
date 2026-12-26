package kr.lumi.player;

/** Run with assertions enabled. No emulator, media files or Android classes required. */
public final class VideoGeometryChecks {
    private static void near(double actual,double expected) {
        assert Math.abs(actual-expected)<.001:actual+" vs "+expected;
    }
    private static void size(VideoGeometry f,double width,double height) {
        near(f.width(),width);
        near(f.height(),height);
    }
    public static void main(String[] args) {
        VideoGeometry f=new VideoGeometry(100);
        assert f.mode==VideoGeometry.FIT;
        f.resize(2400,1080,1280,720);
        size(f,1920,1080);
        assert !f.canPan();
        f.select(VideoGeometry.FILL);
        size(f,2400,1350);
        assert f.canPan();
        f.transform(1,0,0,150,500);
        near(f.x,0);near(f.y,135);
        f.select(VideoGeometry.ORIGINAL);
        size(f,1280,720);
        assert !f.adjusted();
        f.select(VideoGeometry.STRETCH);
        size(f,2400,1080);
        f.transform(2,150,-50,160,-65);
        size(f,4800,2160);
        near(f.x,-140);near(f.y,35);
        f.transform(1,0,0,20000,-20000);
        near(f.x,1200);near(f.y,-540);
        f.resize(1080,2400,1280,720);
        near(f.x,540);near(f.y,-1200);
        f.transform(99,0,0,0,0);
        near(f.zoom,5);
        f.transform(.001,0,0,0,0);
        near(f.zoom,.5);near(f.x,0);near(f.y,0);
        assert !f.canPan();
        f.transform(Double.NaN,10,10,20,20);
        near(f.zoom,.5);
        f.select(VideoGeometry.FIT);
        f.resize(1080,2400,1080,1920);
        size(f,1080,1920);
        f.select(VideoGeometry.FILL);
        size(f,1350,2400);
        f.transform(1,0,0,-400,200);
        near(f.x,-135);near(f.y,0);
        f.select(VideoGeometry.ORIGINAL);
        f.resize(800,600,3840,2160);
        size(f,3840,2160);
        assert f.canPan();
        f.select(f.mode);
        assert !f.adjusted();
        System.out.println("Video sizing, pinch focus, resize and pan limits passed.");
    }
}
