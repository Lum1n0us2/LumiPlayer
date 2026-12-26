package kr.lumi.player;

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
import android.widget.TextView;

/** Playback controls for devices using the native library instead of WebView. */
@android.annotation.SuppressLint("ViewConstructor")
final class BasicPlayer extends FrameLayout {
    private static final String[] MODES={"화면 맞춤","화면 채우기","원본 크기","화면 비율 강제 맞춤"};
    private static final String[] SHORT_MODES={"맞춤","채움","원본","늘림"};
    private final MainActivity owner;
    private final LinearLayout top,bottom;
    private final TextView title,clock,preview,aspect,resetZoom,unlock;
    private final ImageButton previous,toggle,next,back,expand,rotation,options;
    private boolean fullscreen,locked,pinch,panning;
    private int mode;
    private float centerX,centerY,span;
    private final SeekBar bar;
    private final GestureDetector detector;
    private int origin,target,position,duration;
    private boolean playing,tracking,scrubbing,vertical;
    private boolean touchLocked,holding,panStarted;
    private final Runnable hide=()->showBars(false);
    private final Runnable hidePreview=this::clearPreview;
    private final Runnable hideUnlock=this::concealUnlock;

    BasicPlayer(MainActivity owner) {
        super(owner);
        this.owner=owner;
        setClickable(true);
        setMotionEventSplittingEnabled(false);
        setContentDescription("재생 조작 버튼 표시 또는 숨기기");
        top=new LinearLayout(owner);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setBackgroundColor(0xc20d1016);
        top.setPadding(dp(8),0,dp(8),0);
        back=button("목록으로 돌아가기",R.drawable.back,owner::onBackPressed);
        top.addView(back,dp(48),dp(48));
        title=label(16);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setSingleLine();
        top.addView(title,new LinearLayout.LayoutParams(0,-2,1));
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
        bottom.setBackgroundColor(0xc20d1016);
        clock=label(14);
        clock.setPadding(dp(8),0,dp(4),0);
        LinearLayout info=new LinearLayout(owner);
        info.setGravity(Gravity.CENTER_VERTICAL);
        info.addView(clock,new LinearLayout.LayoutParams(0,-2,1));
        options=button("재생 옵션",R.drawable.playback_options,()->owner.command("options",0));
        info.addView(options,dp(48),dp(44));
        expand=button("전체 화면",R.drawable.fullscreen,()->owner.command("fullscreen",fullscreen?0:1));
        info.addView(button("자막 및 오디오",R.drawable.captions,()->owner.command("captions",0)),dp(48),dp(44));
        info.addView(expand,dp(48),dp(44));
        bottom.addView(info,-1,-2);
        bar=new SeekBar(owner);
        bar.setContentDescription("재생 위치");
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar view) {
                tracking=true;
                removeCallbacks(hide);
            }
            @Override public void onProgressChanged(SeekBar view,int value,boolean user) {
                if(!user)return;
                if(tracking)showTime(value);
                else seek(value);
            }
            @Override public void onStopTrackingTouch(SeekBar view) {
                tracking=false;
                seek(view.getProgress());
            }
        });
        bottom.addView(bar,-1,dp(36));
        FrameLayout row=new FrameLayout(owner);
        LinearLayout center=new LinearLayout(owner);
        center.setGravity(Gravity.CENTER);
        previous=button("이전 영상",android.R.drawable.ic_media_previous,()->owner.command("move",-1));
        toggle=button("재생",android.R.drawable.ic_media_play,this::togglePlayback);
        next=button("다음 영상",android.R.drawable.ic_media_next,()->owner.command("move",1));
        GradientDrawable circle=new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(0xff0066ff);
        toggle.setBackground(circle);
        center.addView(previous,dp(64),dp(48));
        center.addView(toggle,dp(52),dp(52));
        center.addView(next,dp(64),dp(48));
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
        if(!tracking && !scrubbing)showTime(position);
        if(playing==active)return;
        playing=active;
        toggle.setContentDescription(playing?"일시 정지":"재생");
        toggle.setImageResource(playing?android.R.drawable.ic_media_pause:android.R.drawable.ic_media_play);
        reveal();
    }
    private void showTime(int value) {
        bar.setMax(duration);
        if(!tracking)bar.setProgress(value);
        clock.setText(getResources().getString(R.string.play_time,elapsed(value),elapsed(duration)));
    }
    private static String elapsed(int ms) {return DateUtils.formatElapsedTime(ms/1000);}
    private void clearPreview() {preview.setVisibility(GONE);}
    private void feedback(String text) {
        removeCallbacks(hidePreview);
        preview.setText(text);
        preview.setVisibility(VISIBLE);
        postDelayed(hidePreview,1000);
        reveal();
    }
    private void preview(int value,boolean hold) {
        removeCallbacks(hidePreview);
        preview.setText(elapsed(value));
        preview.setVisibility(VISIBLE);
        if(!hold)postDelayed(hidePreview,750);
    }
    private void seek(int value) {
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
        captionInset();
        if(show && playing && !tracking && !scrubbing)postDelayed(hide,3100);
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
        postDelayed(hideUnlock,3000);
    }
    private void concealUnlock() {
        removeCallbacks(hideUnlock);
        unlock.setVisibility(GONE);
    }
    private void showGesture(String text) {
        removeCallbacks(hidePreview);
        preview.setText(text);
        preview.setVisibility(VISIBLE);
    }
    void showLevel(boolean volume,int percent) {
        showGesture(percent<0?"음량 조절 불가":(volume?"음량  ":"밝기  ")+percent+"%");
    }
    private void endHold() {
        if(!holding)return;
        holding=false;
        owner.holdSpeed(false);
        clearPreview();
    }
    void cancelInput() {
        endHold();
        long now=SystemClock.uptimeMillis();
        MotionEvent cancel=MotionEvent.obtain(now,now,MotionEvent.ACTION_CANCEL,0,0,0);
        detector.onTouchEvent(cancel);
        cancel.recycle();
        pinch=vertical=scrubbing=panning=tracking=false;
        removeCallbacks(hidePreview);
        clearPreview();
        showTime(position);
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
            if(!isShown() || touchLocked)return false;
            float x=e.getX()/getWidth();
            if(x<1f/3 || x>2f/3)seek(clamp(position+(x<.5f?-10000:10000)));
            else performClick();
            return true;
        }
        @Override public boolean onDoubleTap(MotionEvent e) {
            if(isShown() && !touchLocked)togglePlayback();
            return true;
        }
        @Override public void onLongPress(MotionEvent event) {
            if(!isShown() || !playing || touchLocked || pinch || scrubbing || vertical)return;
            holding=owner.holdSpeed(true);
            if(holding)showGesture("2×  배속 재생");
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
    @Override public boolean performClick() {
        super.performClick();
        if(touchLocked)showUnlock();
        else showBars(top.getVisibility()!=VISIBLE);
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
                postDelayed(hidePreview,650);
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
                    vertical=true;
                    clearPreview();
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
