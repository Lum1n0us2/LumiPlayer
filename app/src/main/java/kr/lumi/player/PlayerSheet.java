package kr.lumi.player;

import android.app.AlertDialog;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Shared scrollable player dialog. Keep the title and Done action visible in landscape. */
abstract class PlayerSheet {
    static final int INK=0xfff4f6fc,HINT=0xffabb5c6,ACCENT=0xff90bfff,PANEL=0xff191e28,CHIP=0xff2a3140;
    final MainActivity owner;
    final LinearLayout content;
    private final Dialog dialog;
    AlertDialog picker;
    private final int height;

    PlayerSheet(MainActivity activity,String title,int height) {
        owner=activity;
        this.height=height;
        dialog=new Dialog(owner,android.R.style.Theme_Material_Dialog_NoActionBar);
        LinearLayout panel=column();
        panel.setBackground(shape(PANEL,20));
        LinearLayout header=row();
        header.setPadding(dp(20),dp(6),dp(8),dp(6));
        TextView heading=label(title,19,INK);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        fill(header,heading,48);
        header.addView(action("완료",this::dismiss),dp(64),dp(48));
        panel.addView(header,-1,-2);
        panel.addView(divider(),-1,dp(1));
        ScrollView scroll=new ScrollView(owner);
        content=column();
        content.setPadding(dp(20),dp(8),dp(20),dp(18));
        scroll.addView(content);
        panel.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        dialog.setContentView(panel);
    }
    void show(Runnable onDismiss) {
        dialog.show();
        Window window=dialog.getWindow();
        if(window==null)return;
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setDimAmount(.36f);
        window.setGravity(Gravity.CENTER);
        View parent=owner.getWindow().getDecorView();
        // Recalculate when the active video rotates or the app enters split screen.
        View.OnLayoutChangeListener resize=(v,l,t,r,b,ol,ot,or,ob)->{
            if(r-l!=or-ol || b-t!=ob-ot)fit(window,v);
        };
        parent.addOnLayoutChangeListener(resize);
        dialog.setOnDismissListener(d->{parent.removeOnLayoutChangeListener(resize);onDismiss.run();});
        fit(window,parent);
    }
    private void fit(Window window,View root) {
        window.setLayout(Math.min(dp(460),root.getWidth()-dp(24)),Math.min(dp(height),root.getHeight()-dp(44)));
    }

    void dismiss() {
        if(picker!=null)picker.dismiss();
        dialog.dismiss();
    }
    int dp(int n) {return Math.round(n*owner.getResources().getDisplayMetrics().density);}
    LinearLayout column() {
        LinearLayout result=new LinearLayout(owner);
        result.setOrientation(LinearLayout.VERTICAL);
        return result;
    }
    LinearLayout row() {
        LinearLayout result=new LinearLayout(owner);
        result.setGravity(Gravity.CENTER_VERTICAL);
        return result;
    }
    void fill(LinearLayout row,View v,int h) {row.addView(v,new LinearLayout.LayoutParams(0,dp(h),1));}
    void equal(LinearLayout row,View v) {
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(44),1);
        lp.setMargins(dp(2),0,dp(2),0);
        row.addView(v,lp);
    }
    TextView label(String text,int size,int color) {
        TextView v=new TextView(owner);
        v.setText(text);v.setTextColor(color);v.setTextSize(size);
        v.setGravity(Gravity.CENTER_VERTICAL);
        return v;
    }
    TextView action(String text,Runnable pressed) {
        TextView v=label(text,14,ACCENT);
        v.setGravity(Gravity.CENTER);v.setFocusable(true);
        v.setOnClickListener(button->pressed.run());
        return v;
    }
    View divider() {
        View line=new View(owner);
        line.setBackgroundColor(0xff343e4f);
        return line;
    }
    GradientDrawable shape(int color,int radius) {
        GradientDrawable box=new GradientDrawable();
        box.setCornerRadius(dp(radius));box.setColor(color);
        return box;
    }
}
