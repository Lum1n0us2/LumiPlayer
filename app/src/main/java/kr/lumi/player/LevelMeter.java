package kr.lumi.player;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

@android.annotation.SuppressLint("ViewConstructor")
final class LevelMeter extends LinearLayout {
    private final ImageView icon;
    private final FrameLayout track;
    private final TextView value;

    LevelMeter(Context context) {
        super(context);
        setGravity(Gravity.CENTER);
        setOrientation(VERTICAL);
        setPadding(dp(8),dp(12),dp(8),dp(12));
        setBackground(box(0xe0101218,16));
        setVisibility(GONE);
        icon=new ImageView(context);
        addView(icon,dp(22),dp(22));
        track=new FrameLayout(context);
        track.setBackground(box(0x44ffffff,5));
        track.setClipToOutline(true);
        track.setForeground(new ClipDrawable(box(0xff83bdff,5),Gravity.BOTTOM,ClipDrawable.VERTICAL));
        LayoutParams bar=new LayoutParams(dp(10),dp(120));
        bar.topMargin=bar.bottomMargin=dp(10);
        addView(track,bar);
        value=new TextView(context);
        value.setTextColor(Color.WHITE);
        value.setTextSize(13);
        value.setGravity(Gravity.CENTER);
        addView(value,-2,-2);
    }
    private GradientDrawable box(int color,int radius) {
        GradientDrawable drawable=new GradientDrawable();
        drawable.setCornerRadius(dp(radius));
        drawable.setColor(color);
        return drawable;
    }
    private int dp(int n) {return Math.round(n*getResources().getDisplayMetrics().density);}

    @Override protected void onMeasure(int w,int h) {
        track.getLayoutParams().height=Math.min(dp(120),Math.max(dp(32),MeasureSpec.getSize(h)/2-dp(88)));
        super.onMeasure(w,h);
    }

    void show(boolean volume,int percent) {
        FrameLayout.LayoutParams params=(FrameLayout.LayoutParams)getLayoutParams();
        boolean end=volume!=(getLayoutDirection()==LAYOUT_DIRECTION_RTL);
        int gravity=Gravity.CENTER_VERTICAL|(end?Gravity.END:Gravity.START);
        if(params.gravity!=gravity) {
            params.gravity=gravity;
            setLayoutParams(params);
        }
        icon.setImageResource(volume?R.drawable.volume:R.drawable.sun);
        icon.setContentDescription(volume?"음량":"밝기");
        track.setVisibility(percent<0?GONE:VISIBLE);
        track.getForeground().setLevel(Math.max(0,percent)*100);
        String label=percent<0?"조절 불가":percent+"%";
        value.setText(label);
        setVisibility(VISIBLE);
    }
}
