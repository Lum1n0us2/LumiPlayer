package kr.lumi.player;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Handler;
import android.view.PixelCopy;
import android.view.SurfaceView;
import android.view.View;

import androidx.media3.common.text.Cue;
import androidx.media3.ui.SubtitleView;
import java.util.List;

@androidx.annotation.OptIn(markerClass=androidx.media3.common.util.UnstableApi.class)
final class SceneImage {
    interface Receiver {void accept(Bitmap bitmap,SceneBounds bounds);}

    // SurfaceView contains only the decoded video. Exclude overlays by construction.
    static void copy(SurfaceView surface,boolean small,Handler main,Receiver result) {
        SceneBounds bounds;
        Bitmap image;
        try {
            View parent=(View)surface.getParent();
            Rect size=surface.getHolder().getSurfaceFrame();
            float sx=surface.getScaleX(),sy=surface.getScaleY();
            double left=surface.getX()+(1-sx)*surface.getPivotX()-parent.getPaddingLeft();
            double top=surface.getY()+(1-sy)*surface.getPivotY()-parent.getPaddingTop();
            bounds=new SceneBounds(size.width(),size.height(),left,top,surface.getWidth()*sx,surface.getHeight()*sy,
                    parent.getWidth()-parent.getPaddingLeft()-parent.getPaddingRight(),
                    parent.getHeight()-parent.getPaddingTop()-parent.getPaddingBottom(),small);
            image=Bitmap.createBitmap(bounds.width,bounds.height,Bitmap.Config.ARGB_8888);
        } catch(RuntimeException | OutOfMemoryError unavailable) {result.accept(null,null);return;}
        try {
            Rect rect=new Rect(bounds.left,bounds.top,bounds.right,bounds.bottom);
            PixelCopy.request(surface,rect,image,status->{
                if(status==PixelCopy.SUCCESS)result.accept(image,bounds);
                else {image.recycle();result.accept(null,null);}
            },main);
        } catch(RuntimeException | OutOfMemoryError failure) {
            image.recycle();
            result.accept(null,null);
        }
    }

    static void drawCaptions(Context owner,Bitmap frame,SceneBounds bounds,CaptionAppearance appearance,
                             List<Cue> displayed) {
        SubtitleView layer=new SubtitleView(owner);
        layer.setApplyEmbeddedFontSizes(false);
        layer.setApplyEmbeddedStyles(false);
        appearance.apply(layer,false);
        layer.setCues(displayed);
        int width=Math.max(1,(int)Math.round(bounds.displayWidth));
        int height=Math.max(1,(int)Math.round(bounds.displayHeight));
        int exact=android.view.View.MeasureSpec.EXACTLY;
        layer.measure(android.view.View.MeasureSpec.makeMeasureSpec(width,exact),
                android.view.View.MeasureSpec.makeMeasureSpec(height,exact));
        layer.layout(0,0,width,height);
        android.graphics.Canvas canvas=new android.graphics.Canvas(frame);
        canvas.scale((float)frame.getWidth()/width,(float)frame.getHeight()/height);
        layer.draw(canvas);
    }
}
