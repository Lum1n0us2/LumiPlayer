package kr.lumi.player;

import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.text.TextUtils;
import android.text.format.DateUtils;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextClock;
import android.widget.TextView;

/** Playback controls for devices using the native library instead of WebView. */
@android.annotation.SuppressLint("ViewConstructor")
final class BasicPlayer extends FrameLayout {
    private static final String[] MODES={"화면 맞춤","화면 채우기","원본 크기","화면 비율 강제 맞춤"};
    private static final String[] SHORT_MODES={"맞춤","채움","원본","늘림"};
    private final MainActivity owner;
    private final SharedPreferences preferences;
    private final LinearLayout top,bottom,info,heading;
    private final FrameLayout row;
    private final LayoutParams wideInfo=new LayoutParams(-1,-1);
    private final LinearLayout.LayoutParams stackedInfo=new LinearLayout.LayoutParams(-1,-2);
    private final TextView title,clock,preview,aspect,resetZoom,unlock,battery;
    private final LevelMeter meter;
    private final GradientDrawable shadeTop=shade(GradientDrawable.Orientation.TOP_BOTTOM);
    private final GradientDrawable shadeBottom=shade(GradientDrawable.Orientation.BOTTOM_TOP);
    private boolean landscape,compact;
    boolean exploring;
    private int hideAfter;
    private final ImageButton previous,toggle,next,back,expand,rotation,options;
    private boolean fullscreen,locked,pinch,panning;
    private int mode;
    private float centerX,centerY,span;
    private final SeekBar bar;
    private final LinearLayout frames;
    private final TextView frameTime;
    private FineSeek drag;
    private final GestureDetector detector;
    private int origin,target,position,duration;
    private boolean playing,tracking,scrubbing,vertical;
    private boolean touchLocked,holding,panStarted;
    private final Runnable hide=()->showBars(false);
    private final Runnable hidePreview=this::clearPreview;
    private final Runnable hideUnlock=this::concealUnlock;
    private final Runnable hideMeter=()->hideLevel();

    BasicPlayer(MainActivity owner) {
        super(owner);
        this.owner=owner;
        preferences=owner.getSharedPreferences("basicLibrary",0);
        setClickable(true);
        setWillNotDraw(false);
        setMotionEventSplittingEnabled(false);
        setContentDescription("재생 조작 버튼 표시 또는 숨기기");
        top=new LinearLayout(owner);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(8),0,dp(8),0);
        back=button("목록으로 돌아가기",R.drawable.back,owner::onBackPressed);
        top.addView(back,dp(48),dp(48));
        title=label(16);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setSingleLine();
        heading=new LinearLayout(owner);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        heading.setOrientation(LinearLayout.VERTICAL);
        heading.addView(title,-1,-2);
        LinearLayout status=new LinearLayout(owner);
        status.setGravity(Gravity.CENTER_VERTICAL);
        TextClock localTime=new TextClock(owner);
        localTime.setFormat12Hour("HH:mm");
        localTime.setFormat24Hour("HH:mm");
        localTime.setTextSize(12);
        localTime.setSingleLine();
        localTime.setTextColor(Color.WHITE);
        status.addView(localTime);
        battery=label(12);
        battery.setSingleLine();
        battery.setCompoundDrawablesWithIntrinsicBounds(R.drawable.battery,0,0,0);
        battery.setCompoundDrawablePadding(dp(3));
        battery.setPadding(dp(9),0,dp(6),0);
        battery.setVisibility(GONE);
        status.addView(battery);
        heading.addView(status,-2,-2);
        top.addView(heading,new LinearLayout.LayoutParams(0,-2,1));
        resetZoom=label(13);
        resetZoom.setGravity(Gravity.CENTER);
        resetZoom.setTextColor(0xff9bc9ff);
        resetZoom.setOnClickListener(v->{
            owner.command("resetZoom",0);
            feedback(MODES[mode]);
        });
        top.addView(resetZoom,dp(58),dp(48));
        aspect=label(14);
        aspect.setGravity(Gravity.CENTER);
        aspect.setCompoundDrawablesWithIntrinsicBounds(R.drawable.aspect,0,0,0);
        aspect.setCompoundDrawablePadding(dp(4));
        aspect.setOnClickListener(v->{
            owner.command("aspect",(mode+1)%VideoGeometry.COUNT);
            feedback(MODES[mode]);
        });
        top.addView(aspect,dp(72),dp(48));
        rotation=button("화면 회전 잠금",R.drawable.rotation_open,()->{
            owner.command("rotation",locked?0:1);
            feedback(locked?"화면 회전 잠금":"화면 회전 잠금 해제");
        });
        top.addView(rotation,dp(48),dp(48));
        addView(top,new LayoutParams(-1,dp(56),Gravity.TOP));

        bottom=new LinearLayout(owner);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setPadding(dp(8),dp(8),dp(8),dp(10));
        clock=label(14);
        clock.setGravity(Gravity.CENTER_VERTICAL);
        clock.setSingleLine();
        clock.setAutoSizeTextTypeUniformWithConfiguration(10,14,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        clock.setPadding(dp(8),0,dp(4),0);
        info=new LinearLayout(owner);
        info.setGravity(Gravity.CENTER_VERTICAL);
        info.addView(clock,new LinearLayout.LayoutParams(0,dp(40),1));
        options=button("재생 옵션",R.drawable.playback_options,()->owner.command("options",0));
        info.addView(options,dp(48),dp(48));
        expand=button("전체 화면",R.drawable.fullscreen,()->owner.command("fullscreen",fullscreen?0:1));
        info.addView(button("자막 및 오디오",R.drawable.captions,()->owner.command("captions",0)),dp(48),dp(48));
        info.addView(expand,dp(48),dp(48));
        frames=new LinearLayout(owner);
        frames.setGravity(Gravity.CENTER);
        frames.setVisibility(GONE);
        frames.addView(button("이전 프레임",R.drawable.frame_back,()->owner.command("frame",-1)),dp(48),dp(48));
        frameTime=label(15);
        frameTime.setGravity(Gravity.CENTER);
        frameTime.setSingleLine();
        frameTime.setTypeface(android.graphics.Typeface.MONOSPACE);
        frameTime.setAutoSizeTextTypeUniformWithConfiguration(10,15,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        frames.addView(frameTime,dp(126),dp(48));
        frames.addView(button("다음 프레임",R.drawable.frame_forward,()->owner.command("frame",1)),dp(48),dp(48));
        frames.addView(button("장면 저장",R.drawable.capture_scene,()->owner.command("capture",0)),dp(48),dp(48));
        bottom.addView(frames,-1,dp(48));
        bottom.addView(info,stackedInfo);
        bar=new SeekBar(owner) {
            @Override public boolean onTouchEvent(MotionEvent event) {
                boolean click=tracking && event.getActionMasked()==MotionEvent.ACTION_UP;
                boolean handled=seekTouch(event);
                if(click && handled)performClick();
                return handled;
            }
            @Override public boolean performClick() {return super.performClick();}
        };
        bar.setContentDescription("재생 위치");
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(0xff0066ff));
        bar.setThumbTintList(android.content.res.ColorStateList.valueOf(0xff64a5ff));
        bar.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0x90ffffff));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar view) {}
            @Override public void onStopTrackingTouch(SeekBar view) {}
            @Override public void onProgressChanged(SeekBar view,int value,boolean user) {
                // Keyboard and accessibility adjustments take effect immediately.
                if(user && !tracking) {
                    origin=position;
                    seek(value);
                }
            }
        });
        bottom.addView(bar,-1,dp(48));
        row=new FrameLayout(owner);
        LinearLayout center=new LinearLayout(owner);
        center.setGravity(Gravity.CENTER);
        previous=button("이전 영상",android.R.drawable.ic_media_previous,()->owner.command("move",-1));
        toggle=button("재생",android.R.drawable.ic_media_play,this::togglePlayback);
        next=button("다음 영상",android.R.drawable.ic_media_next,()->owner.command("move",1));
        GradientDrawable circle=new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(0xff0066ff);
        toggle.setBackground(circle);
        center.addView(previous,dp(56),dp(48));
        center.addView(toggle,dp(52),dp(52));
        center.addView(next,dp(56),dp(48));
        row.addView(center,new LayoutParams(-2,-1,Gravity.CENTER));
        row.addView(button("터치 잠금",R.drawable.touch_lock,()->owner.command("touchLock",1)),
                new LayoutParams(dp(48),dp(48),Gravity.START|Gravity.CENTER_VERTICAL));
        row.addView(button("화면 속 화면 (PiP)",R.drawable.picture_in_picture,()->owner.command("pip",0)),
                new LayoutParams(dp(48),dp(48),Gravity.END|Gravity.CENTER_VERTICAL));
        bottom.addView(row,-1,dp(52));
        addView(bottom,new LayoutParams(-1,-2,Gravity.BOTTOM));

        preview=label(20);
        preview.setPadding(dp(16),dp(8),dp(16),dp(8));
        GradientDrawable box=new GradientDrawable();
        box.setCornerRadius(dp(8));
        box.setColor(0xe0101218);
        preview.setBackground(box);
        preview.setVisibility(GONE);
        addView(preview,new LayoutParams(-2,-2,Gravity.CENTER));
        meter=new LevelMeter(owner);
        LayoutParams meterParams=new LayoutParams(dp(60),-2,Gravity.CENTER_VERTICAL|Gravity.START);
        meterParams.leftMargin=meterParams.rightMargin=dp(22);
        addView(meter,meterParams);
        unlock=label(15);
        unlock.setText("잠금 해제");
        unlock.setContentDescription("터치 잠금 해제");
        unlock.setGravity(Gravity.CENTER);
        unlock.setCompoundDrawablesWithIntrinsicBounds(R.drawable.touch_lock,0,0,0);
        unlock.setCompoundDrawablePadding(dp(8));
        unlock.setPadding(dp(16),0,dp(16),0);
        GradientDrawable background=new GradientDrawable();
        background.setColor(0xe0101218);
        background.setCornerRadius(dp(24));
        unlock.setBackground(background);
        unlock.setVisibility(GONE);
        unlock.setOnClickListener(v->owner.command("touchLock",0));
        LayoutParams unlockParams=new LayoutParams(-2,dp(48),Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
        unlockParams.bottomMargin=dp(24);
        addView(unlock,unlockParams);
        bottom.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->captionInset());
        detector=new GestureDetector(owner,new Gestures());
    }

    private static GradientDrawable shade(GradientDrawable.Orientation direction) {
        return new GradientDrawable(direction,new int[]{0xe0000000,0xb0000000,0x70000000,0x24000000,0});
    }
    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if(top.getVisibility()!=VISIBLE)return;
        int h=getHeight();
        shadeTop.setBounds(0,0,getWidth(),top.getHeight()+Math.min(dp(72),h/5));
        shadeBottom.setBounds(0,bottom.getTop()-Math.min(dp(86),h/4),getWidth(),h);
        shadeTop.draw(canvas);
        shadeBottom.draw(canvas);
    }
    @Override protected void onMeasure(int width,int height) {
        int w=MeasureSpec.getSize(width),h=MeasureSpec.getSize(height);
        if(compact!=(w<dp(360))) {
            compact=w<dp(360);
            aspect.getLayoutParams().width=dp(compact?48:72);
            aspect.setCompoundDrawablesWithIntrinsicBounds(compact?0:R.drawable.aspect,0,0,0);
        }
        boolean wide=w>h && w>=dp(568);
        if(landscape!=wide) {
            landscape=wide;
            heading.setOrientation(wide?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
            battery.setPadding(dp(9),0,dp(wide?16:6),0);
            LinearLayout.LayoutParams params=(LinearLayout.LayoutParams)title.getLayoutParams();
            params.width=wide?0:-1;
            params.weight=wide?1:0;
            bottom.setPadding(dp(8),0,dp(8),dp(wide?6:10));
            if(wide) {
                bottom.removeView(info);
                info.setPadding(dp(48),0,dp(48),0);
                row.addView(info,0,wideInfo);
            } else {
                row.removeView(info);
                info.setPadding(0,0,0,0);
                bottom.addView(info,1,stackedInfo);
            }
        }
        super.onMeasure(width,height);
    }
    void battery(int percent) {
        battery.setVisibility(percent<0?GONE:VISIBLE);
        String label=percent+"%";
        battery.setText(label);
        battery.setContentDescription("배터리 "+label);
    }

    void display(int mode,boolean locked,int percent,boolean adjusted) {
        this.mode=mode;
        this.locked=locked;
        aspect.setText(SHORT_MODES[mode]);
        aspect.setContentDescription("화면 비율 변경 · "+MODES[mode]);
        rotation.setContentDescription(locked?"화면 회전 잠금 해제":"화면 회전 잠금");
        rotation.setImageResource(locked?R.drawable.rotation_locked:R.drawable.rotation_open);
        rotation.setColorFilter(locked?0xff9bc9ff:Color.WHITE);
        resetZoom.setVisibility(adjusted?VISIBLE:GONE);
        String level=percent+"%";
        resetZoom.setText(level);
        resetZoom.setContentDescription("확대 및 위치 초기화 · "+level);
        if(pinch)feedback(level);
    }
    void setFullscreen(boolean value) {
        fullscreen=value;
        expand.setImageResource(value?R.drawable.exit_fullscreen:R.drawable.fullscreen);
        expand.setContentDescription(value?"전체 화면 종료":"전체 화면");
        back.setContentDescription(value?"전체 화면 종료":"목록으로 돌아가기");
        reveal();
    }
    void track(String name) {
        cancelInput();
        hideAfter=BasicLibrary.hideDelay(preferences)*1000;
        title.setText(name);
        clearPreview();
        tracking=scrubbing=panning=pinch=false;
        sync(false,0,0);
        reveal();
    }
    void options(boolean hasPrevious,boolean hasNext,boolean active) {
        previous.setEnabled(hasPrevious);
        next.setEnabled(hasNext);
        previous.setAlpha(hasPrevious?1f:.35f);
        next.setAlpha(hasNext?1f:.35f);
        options.setColorFilter(active?0xff9bc9ff:Color.WHITE);
    }
    private void togglePlayback() {
        owner.command(playing?"pause":"resume",0);
        reveal();
    }
    void sync(boolean active,int value,int length) {
        if(!active && holding)endHold();
        duration=Math.max(0,length);
        position=Math.max(0,value);
        frames.setVisibility(!active && duration>0?VISIBLE:GONE);
        if(!tracking && !scrubbing)showTime(position);
        if(playing==active)return;
        playing=active;
        toggle.setContentDescription(playing?"일시 정지":"재생");
        toggle.setImageResource(playing?android.R.drawable.ic_media_pause:android.R.drawable.ic_media_play);
        reveal();
    }
    private void showTime(int value) {
        bar.setMax(duration);
        bar.setProgress(value);
        frameTime.setText(precise(value));
        clock.setText(getResources().getString(R.string.play_time,elapsed(value),elapsed(duration)));
    }
    private static String precise(int ms) {
        return elapsed(ms)+String.format(java.util.Locale.ROOT,".%03d",ms%1000);
    }
    private static String elapsed(int ms) {return DateUtils.formatElapsedTime(ms/1000);}
    private void clearPreview() {preview.setVisibility(GONE);}
    private void feedback(String text) {
        owner.previewScene(-1,0,false);
        removeCallbacks(hidePreview);
        preview.setText(text);
        preview.setVisibility(VISIBLE);
        postDelayed(hidePreview,1000);
        reveal();
    }
    private void preview(int value,boolean hold) {
        removeCallbacks(hidePreview);
        clearPreview();
        hideLevel();
        owner.previewScene(value,origin,hold);
    }
    private void seek(int value) {
        if(touchLocked)return;
        owner.command("seek",value);
        preview(value,false);
        reveal();
    }
    void reveal() {showBars(true);}
    void captionInset() {
        owner.captionInset(isShown() && bottom.getVisibility()==VISIBLE && getHeight()>0?(double)bottom.getHeight()/getHeight():0);
    }
    private void showBars(boolean show) {
        removeCallbacks(hide);
        if(touchLocked) {
            if(show)showUnlock();
            show=false;
        }
        top.setVisibility(show?VISIBLE:GONE);
        bottom.setVisibility(show?VISIBLE:GONE);
        invalidate();
        captionInset();
        if(!exploring && show && playing && !tracking && !scrubbing && hideAfter>0)postDelayed(hide,hideAfter);
    }

    void setTouchLocked(boolean locked) {
        touchLocked=locked;
        setContentDescription(locked?"잠금 해제 버튼 표시":"재생 조작 버튼 표시 또는 숨기기");
        concealUnlock();
        reveal();
    }
    private void showUnlock() {
        removeCallbacks(hideUnlock);
        unlock.setVisibility(VISIBLE);
        if(!exploring)postDelayed(hideUnlock,3000);
    }
    private void concealUnlock() {
        removeCallbacks(hideUnlock);
        unlock.setVisibility(GONE);
    }
    private void showGesture(String text) {
        owner.previewScene(-1,0,false);
        hideLevel();
        removeCallbacks(hidePreview);
        preview.setText(text);
        preview.setVisibility(VISIBLE);
    }
    void showLevel(boolean volume,int percent) {
        owner.previewScene(-1,0,false);
        clearPreview();
        removeCallbacks(hideMeter);
        meter.show(volume,percent);
    }
    private void hideLevel() {
        removeCallbacks(hideMeter);
        meter.setVisibility(GONE);
    }
    private void endHold() {
        if(!holding)return;
        holding=false;
        owner.holdSpeed(false);
        clearPreview();
    }
    void cancelInput() {
        endHold();
        hideLevel();
        owner.previewScene(-1,0,false);
        boolean seeking=tracking || scrubbing;
        drag=null;
        bar.setPressed(false);
        long now=SystemClock.uptimeMillis();
        MotionEvent cancel=MotionEvent.obtain(now,now,MotionEvent.ACTION_CANCEL,0,0,0);
        detector.onTouchEvent(cancel);
        cancel.recycle();
        pinch=vertical=scrubbing=panning=tracking=false;
        removeCallbacks(hidePreview);
        clearPreview();
        showTime(position);
        if(seeking)reveal();
    }
    @Override protected void onDetachedFromWindow() {
        cancelInput();
        removeCallbacks(hide);
        removeCallbacks(hideUnlock);
        super.onDetachedFromWindow();
    }

    private final class Gestures extends GestureDetector.SimpleOnGestureListener {
        @Override public boolean onDown(MotionEvent e) {
            origin=position;
            panning=owner.canPan();
            panStarted=false;
            vertical=scrubbing=false;
            return true;
        }
        @Override public boolean onSingleTapConfirmed(MotionEvent e) {
            gesture(Controls.Gesture.TAP,e);
            return true;
        }
        @Override public boolean onDoubleTap(MotionEvent e) {
            gesture(Controls.Gesture.DOUBLE,e);
            return true;
        }
        @Override public void onLongPress(MotionEvent event) {
            gesture(Controls.Gesture.HOLD,event);
        }
        private void gesture(Controls.Gesture gesture,MotionEvent event) {
            if(!isShown() || getWidth()==0 || pinch || scrubbing || vertical || panStarted)return;
            float x=event.getX()/getWidth();
            switch(gesture.action(preferences,x,touchLocked)) {
                case "controls" -> performClick();
                case "toggle" -> togglePlayback();
                case "seek" -> {
                    origin=position;
                    seek(Controls.seekTarget(preferences,position,duration,x));
                }
                case "boost" -> {
                    if(playing && owner.holdSpeed(true)) {
                        holding=true;
                        showGesture("2×  배속 재생");
                    }
                }
            }
        }
        @Override public boolean onScroll(MotionEvent start,MotionEvent e,float dx,float dy) {
            if(start==null || holding || e.getPointerCount()!=1)return false;
            float distance=e.getX()-start.getX(),rise=start.getY()-e.getY();
            float side=start.getX()/getWidth();
            if(vertical || (!scrubbing && !panStarted && Math.abs(rise)>Math.abs(distance)
                    && (!panning || side<.25f || side>.75f))) {
                owner.adjustLevel(side>=.5f,rise/getHeight(),!vertical);
                vertical=true;
                return true;
            }
            if(panning) {
                panStarted=true;
                owner.transform(BasicPlayer.this,1,e.getX()+dx,e.getY()+dy,e.getX(),e.getY());
                return true;
            }
            scrubbing=true;
            target=clamp(origin+Math.round(distance/getWidth()*Math.min(120000,duration)));
            showTime(target);
            preview(target,true);
            reveal();
            return true;
        }
        private int clamp(int t) {return Math.max(0,Math.min(t,duration));}
    }
    private boolean seekTouch(MotionEvent event) {
        if(touchLocked || duration<=0)return false;
        int action=event.getActionMasked();
        float x=event.getX()-bar.getPaddingLeft(),y=event.getY();
        if(action==MotionEvent.ACTION_DOWN) {
            origin=position;
            drag=new FineSeek(duration,bar.getWidth()-bar.getPaddingLeft()-bar.getPaddingRight(),
                    getResources().getDisplayMetrics().density,x,y);
            tracking=true;
            bar.setPressed(true);
            removeCallbacks(hide);
        }
        if(!tracking || drag==null)return true;
        if(action==MotionEvent.ACTION_CANCEL || action==MotionEvent.ACTION_POINTER_DOWN) {
            cancelInput();
            return true;
        }
        int value=drag.move(x,y);
        showTime(value);
        if(action==MotionEvent.ACTION_UP) {
            tracking=false;
            drag=null;
            bar.setPressed(false);
            seek(value);
        } else {
            preview(value,true);
            if(drag.divisor()>1)clock.setText(getResources().getString(R.string.seek_precision,drag.divisor(),precise(value)));
        }
        return true;
    }
    @Override public boolean performClick() {
        super.performClick();
        if(touchLocked)showUnlock();
        else showBars(exploring || top.getVisibility()!=VISIBLE);
        return true;
    }
    // Single taps call performClick from onSingleTapConfirmed, after the double-tap timeout.
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    @Override public boolean onTouchEvent(MotionEvent event) {
        int action=event.getActionMasked();
        if(touchLocked) {
            if(action==MotionEvent.ACTION_DOWN)showUnlock();
            return true;
        }
        if(action==MotionEvent.ACTION_POINTER_DOWN && !pinch) {
            cancelInput();
            pinch=true;
        }
        if(pinch) {
            if(event.getPointerCount()==2 &&
                    (action==MotionEvent.ACTION_POINTER_DOWN || action==MotionEvent.ACTION_MOVE)) {
                float x=(event.getX(0)+event.getX(1))/2,y=(event.getY(0)+event.getY(1))/2;
                float distance=(float)Math.hypot(event.getX(1)-event.getX(0),event.getY(1)-event.getY(0));
                if(action==MotionEvent.ACTION_MOVE && span>0 && distance>0)
                    owner.transform(this,distance/span,centerX,centerY,x,y);
                centerX=x;centerY=y;span=distance;
            } else span=0;
            // Consume the remaining finger, so lifting it cannot skip or seek.
            if(action==MotionEvent.ACTION_UP || action==MotionEvent.ACTION_CANCEL)pinch=false;
            return true;
        }
        detector.onTouchEvent(event);
        if(action==MotionEvent.ACTION_UP || action==MotionEvent.ACTION_CANCEL) {
            endHold();
            if(vertical) {
                vertical=false;
                if(action==MotionEvent.ACTION_CANCEL)hideLevel();
                else postDelayed(hideMeter,650);
            }
        }
        if(scrubbing) {
            switch(event.getActionMasked()) {
                case MotionEvent.ACTION_UP:
                    scrubbing=false;
                    seek(target);
                    break;
                case MotionEvent.ACTION_CANCEL:
                    scrubbing=false;
                    owner.previewScene(-1,0,false);
                    showTime(position);
                    reveal();
                    break;
            }
        }
        return true;
    }
    private int dp(int n) {return Math.round(getResources().getDisplayMetrics().density*n);}
    private TextView label(int size) {
        TextView t=new TextView(owner);
        t.setTextColor(Color.WHITE);
        t.setTextSize(size);
        return t;
    }
    private ImageButton button(String description,int icon,Runnable action) {
        ImageButton b=new ImageButton(owner);
        b.setBackgroundColor(Color.TRANSPARENT);
        b.setImageResource(icon);
        b.setColorFilter(Color.WHITE);
        b.setContentDescription(description);
        b.setOnClickListener(v->action.run());
        return b;
    }
}
