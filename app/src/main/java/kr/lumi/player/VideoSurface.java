package kr.lumi.player;

import android.content.Context;
import androidx.media3.exoplayer.ExoPlayer;
import android.view.SurfaceView;

/** The display may disappear on lock or rotation. Its lifetime is independent of playback. */
@android.annotation.SuppressLint("ViewConstructor")
final class VideoSurface extends SurfaceView {
    private ExoPlayer player;
    final VideoGeometry frame;
    private final Runnable onDisplayChanged;
    private int width,height;
    private boolean pip;

    VideoSurface(Context context,int mode,Runnable onDisplayChanged) {
        super(context);
        this.onDisplayChanged=onDisplayChanged;
        frame=new VideoGeometry(mode);
    }
    void attach(ExoPlayer next) {
        if(player==next)return;
        if(player!=null)player.clearVideoSurfaceView(this);
        player=next;
        if(player!=null)player.setVideoSurfaceView(this);
    }
    void size(int w,int h) {
        if(w<=0 || h<=0 || (width==w && height==h))return;
        width=w;height=h;
        getHolder().setFixedSize(w,h);
        requestLayout();
    }
    void pictureInPicture(boolean enabled) {
        if(pip==enabled)return;
        pip=enabled;
        requestLayout();
    }
    void select(int mode) {
        frame.select(mode);
        applyFrame();
    }
    void transform(double factor,double fromX,double fromY,double toX,double toY) {
        if(pip)return;
        frame.transform(factor,fromX,fromY,toX,toY);
        applyFrame();
    }
    private void applyFrame() {
        // Keep the decoder surface fixed. Transform only its display, never the controls.
        boolean use=!pip && frame.width()>0 && getMeasuredWidth()>0 && getMeasuredHeight()>0;
        setScaleX(use?(float)(frame.width()/getMeasuredWidth()):1f);
        setScaleY(use?(float)(frame.height()/getMeasuredHeight()):1f);
        setTranslationX(use?(float)frame.x:0f);
        setTranslationY(use?(float)frame.y:0f);
        if(!pip)onDisplayChanged.run();
    }
    @Override protected void onMeasure(int widthSpec,int heightSpec) {
        int w=MeasureSpec.getSize(widthSpec),h=MeasureSpec.getSize(heightSpec);
        if(width>0 && height>0) {
            if(!pip)frame.resize(w,h,width,height);
            double fit=Math.min((double)w/width,(double)h/height);
            w=Math.max(1,(int)Math.round(width*fit));
            h=Math.max(1,(int)Math.round(height*fit));
        }
        setMeasuredDimension(w,h);
        applyFrame();
    }
}
