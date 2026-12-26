package kr.lumi.player;

/** Map the visible portion of a transformed decoder surface back to its pixel buffer. */
final class SceneBounds {
    final int left,top,right,bottom,width,height;
    final double displayWidth,displayHeight;

    SceneBounds(int sourceWidth,int sourceHeight,double x,double y,double w,double h,
                int viewportWidth,int viewportHeight,boolean thumbnail) {
        if(sourceWidth<=0 || sourceHeight<=0 || w<=0 || h<=0 || !Double.isFinite(x+y+w+h))
            throw new IllegalArgumentException("No surface");
        double x1=Math.max(0,x),x2=Math.min(viewportWidth,x+w);
        double y1=Math.max(0,y),y2=Math.min(viewportHeight,y+h);
        displayWidth=x2-x1;
        displayHeight=y2-y1;
        if(displayWidth<=0 || displayHeight<=0)throw new IllegalArgumentException("No visible video");
        left=(int)Math.round((x1-x)*sourceWidth/w);
        right=(int)Math.round((x2-x)*sourceWidth/w);
        top=(int)Math.round((y1-y)*sourceHeight/h);
        bottom=(int)Math.round((y2-y)*sourceHeight/h);
        if(right<=left || bottom<=top)throw new IllegalArgumentException("Empty crop");
        // Preserve the on-screen aspect ratio (including stretch) without upscaling.
        double scale=Math.min((right-left)/displayWidth,(bottom-top)/displayHeight);
        scale=Math.min(scale,(thumbnail?320:4096)/Math.max(displayWidth,displayHeight));
        scale=Math.min(scale,Math.sqrt(8294400.0/(displayWidth*displayHeight)));
        width=Math.max(1,(int)Math.round(displayWidth*scale));
        height=Math.max(1,(int)Math.round(displayHeight*scale));
    }
}
