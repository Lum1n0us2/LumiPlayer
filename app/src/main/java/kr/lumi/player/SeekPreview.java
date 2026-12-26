package kr.lumi.player;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.format.DateUtils;
import android.util.LruCache;
import android.view.Gravity;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.IOException;
import java.util.concurrent.Executor;

/** A single video source and a non-interactive overlay shared by both controllers. */
@android.annotation.SuppressLint("ViewConstructor")
final class SeekPreview extends LinearLayout {
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final ImageView image;
    private final TextView time;
    private final Executor worker;
    private final Uri uri;
    private final LruCache<Integer,Bitmap> cache=new LruCache<>(8);
    private final Runnable request=this::requestFrame;
    private final Runnable hide=this::dismiss;
    private int target=-1,displayed=-1;
    private boolean decoding;
    private long nextRequest;
    // Only the single decoder thread opens, uses or releases the retriever.
    private MediaMetadataRetriever source;

    SeekPreview(Context context,Uri uri,Executor worker) {
        super(context);
        this.uri=uri;
        this.worker=worker;
        setOrientation(VERTICAL);
        setGravity(Gravity.CENTER);
        setVisibility(GONE);
        setPadding(dp(3),dp(3),dp(3),dp(3));
        GradientDrawable box=new GradientDrawable();
        box.setColor(0xf0101218);
        box.setStroke(dp(1),0x60ffffff);
        box.setCornerRadius(dp(9));
        setBackground(box);
        image=new ImageView(context);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setVisibility(GONE);
        addView(image,dp(168),dp(94));
        time=new TextView(context);
        time.setTextSize(15);
        time.setTextColor(Color.WHITE);
        time.setGravity(Gravity.CENTER);
        time.setPadding(dp(12),dp(4),dp(12),dp(4));
        addView(time,-2,-2);
    }

    private int dp(int n) {return Math.round(n*getResources().getDisplayMetrics().density);}

    @Override protected void onMeasure(int w,int h) {
        int height=MeasureSpec.getSize(h);
        image.getLayoutParams().height=Math.min(dp(94),height/4);
        image.getLayoutParams().width=image.getLayoutParams().height*16/9;
        setTranslationY(-Math.min(dp(28),height*.065f));
        super.onMeasure(w,h);
    }

    void show(int ms,int origin,boolean hold) {
        ui.removeCallbacks(hide);
        if(!hold)ui.postDelayed(hide,800);
        int delta=Math.round((ms-origin)/1000f);
        String text=DateUtils.formatElapsedTime(ms/1000);
        if(delta!=0)text+="  ("+(delta>0?"+":"−")+DateUtils.formatElapsedTime(Math.abs(delta))+")";
        time.setText(text);
        setVisibility(VISIBLE);
        int key=ms/250*250;
        if(target==key)return;
        target=key;
        ui.removeCallbacks(request);
        Bitmap hit=cache.get(key);
        if(hit!=null)display(key,hit);
        else {
            // Keep the preview's size stable as frames arrive. Hide the old
            // scene immediately on large jumps, even on a slow decoder.
            if(displayed>=0 && Math.abs(key-displayed)>750)image.setVisibility(INVISIBLE);
            if(!decoding)requestFrame();
        }
    }

    private void display(int key,Bitmap frame) {
        displayed=frame==null?-1:key;
        image.setImageBitmap(frame);
        image.setVisibility(frame==null?GONE:VISIBLE);
    }

    // Keep one decode in flight. A drag only changes the next requested timestamp.
    private void requestFrame() {
        if(target<0 || decoding || cache.get(target)!=null)return;
        long now=SystemClock.uptimeMillis();
        if(now<nextRequest) {
            ui.postAtTime(request,nextRequest);
            return;
        }
        nextRequest=now+90;
        int key=target;
        decoding=true;
        worker.execute(()->{
            Bitmap frame=decode(key*1000L);
            ui.post(()->{
                decoding=false;
                if(target<0)return;
                if(frame!=null)cache.put(key,frame);
                if(key==target)display(key,frame);
                else {
                    if(frame!=null && Math.abs(key-target)<=750 && cache.get(target)==null)
                        display(key,frame);
                    requestFrame();
                }
            });
        });
    }

    private Bitmap decode(long us) {
        try {
            if(source==null) {
                source=new MediaMetadataRetriever();
                source.setDataSource(getContext().getApplicationContext(),uri);
            }
            if(Build.VERSION.SDK_INT>=27)
                return source.getScaledFrameAtTime(us,MediaMetadataRetriever.OPTION_CLOSEST,336,189);
            Bitmap frame=source.getFrameAtTime(us,MediaMetadataRetriever.OPTION_CLOSEST);
            if(frame==null)return null;
            float scale=Math.min(336f/frame.getWidth(),189f/frame.getHeight());
            if(scale>=1)return frame;
            Bitmap small=Bitmap.createScaledBitmap(frame,Math.max(1,Math.round(frame.getWidth()*scale)),
                    Math.max(1,Math.round(frame.getHeight()*scale)),true);
            if(small!=frame)frame.recycle();
            return small;
        } catch(RuntimeException | OutOfMemoryError unavailable) {
            release();
            return null;
        }
    }

    private void release() {
        if(source==null)return;
        try {source.release();} catch(IOException | RuntimeException ignored) {}
        source=null;
    }

    void dismiss() {
        if(target<0)return;
        target=-1;
        ui.removeCallbacks(hide);
        ui.removeCallbacks(request);
        setVisibility(GONE);
        display(-1,null);
        worker.execute(this::release);
    }
}
