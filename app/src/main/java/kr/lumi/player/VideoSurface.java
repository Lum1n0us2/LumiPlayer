package kr.lumi.player;

import android.content.Context;
import android.media.MediaPlayer;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

/** The display may disappear on lock or rotation. Its lifetime is independent of playback. */
@android.annotation.SuppressLint("ViewConstructor")
final class VideoSurface extends SurfaceView implements SurfaceHolder.Callback {
    private MediaPlayer player;
    private int width,height;
    private boolean available;

    VideoSurface(Context context) {
        super(context);
        getHolder().addCallback(this);
    }
    void attach(MediaPlayer next) {
        if(player==next)return;
        if(player!=null && available)player.setDisplay(null);
        player=next;
        if(player!=null && available)player.setDisplay(getHolder());
    }
    void size(int w,int h) {
        if(w<=0 || h<=0 || (width==w && height==h))return;
        width=w;height=h;
        getHolder().setFixedSize(w,h);
        requestLayout();
    }
    @Override public void surfaceCreated(SurfaceHolder holder) {
        available=true;
        if(player!=null)player.setDisplay(holder);
    }
    @Override public void surfaceChanged(SurfaceHolder h,int format,int w,int height) {}
    @Override public void surfaceDestroyed(SurfaceHolder holder) {
        available=false;
        if(player!=null)player.setDisplay(null);
    }
    @Override protected void onMeasure(int widthSpec,int heightSpec) {
        int w=MeasureSpec.getSize(widthSpec),h=MeasureSpec.getSize(heightSpec);
        if(width>0 && height>0) {
            double fit=Math.min((double)w/width,(double)h/height);
            w=(int)Math.round(width*fit);
            h=(int)Math.round(height*fit);
        }
        setMeasuredDimension(w,h);
    }
}
