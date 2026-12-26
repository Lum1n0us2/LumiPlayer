package kr.lumi.player;

/** Pixel coordinates relative to the viewport centre, independent of player controls. */
final class VideoGeometry {
    static final int FIT=0,FILL=1,ORIGINAL=2,STRETCH=3,COUNT=4;
    int mode;
    double zoom=1,x,y;
    private double baseWidth,baseHeight;
    private int viewportWidth,viewportHeight,sourceWidth,sourceHeight;

    VideoGeometry(int saved) {
        mode=saved>=FIT && saved<COUNT?saved:FIT;
    }

    void resize(int vw,int vh,int sw,int sh) {
        if(vw<=0 || vh<=0 || sw<=0 || sh<=0)return;
        double oldWidth=width(),oldHeight=height();
        viewportWidth=vw;viewportHeight=vh;
        sourceWidth=sw;sourceHeight=sh;
        double sx=(double)vw/sw,sy=(double)vh/sh;
        double scale=mode==FILL?Math.max(sx,sy):mode==ORIGINAL?1:Math.min(sx,sy);
        baseWidth=mode==STRETCH?vw:sw*scale;
        baseHeight=mode==STRETCH?vh:sh*scale;
        // Preserve the point under the centre during a window resize or a rotation.
        if(oldWidth>0 && oldHeight>0) {
            x*=width()/oldWidth;
            y*=height()/oldHeight;
        }
        constrain();
    }

    void select(int value) {
        if(value<FIT || value>=COUNT)return;
        mode=value;
        zoom=1;
        x=y=0;
        resize(viewportWidth,viewportHeight,sourceWidth,sourceHeight);
    }

    double width() {return baseWidth*zoom;}
    double height() {return baseHeight*zoom;}
    boolean canPan() {return width()>viewportWidth+.5 || height()>viewportHeight+.5;}
    boolean adjusted() {return zoom!=1 || x!=0 || y!=0;}

    // Map the previous finger midpoint to its new location, including at zoom limits.
    void transform(double factor,double fromX,double fromY,double toX,double toY) {
        if(baseWidth==0 || factor<=0 || !Double.isFinite(factor) ||
                !Double.isFinite(fromX+fromY+toX+toY))return;
        double next=Math.max(.5,Math.min(5,zoom*factor));
        x=toX+(x-fromX)*next/zoom;
        y=toY+(y-fromY)*next/zoom;
        zoom=next;
        constrain();
    }

    private void constrain() {
        double dx=Math.max(0,(width()-viewportWidth)/2),dy=Math.max(0,(height()-viewportHeight)/2);
        x=Math.min(dx,Math.max(-dx,x));
        y=Math.min(dy,Math.max(-dy,y));
    }
}
