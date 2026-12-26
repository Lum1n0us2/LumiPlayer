package kr.lumi.player;

import android.app.AlertDialog;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.media3.common.C;
import androidx.media3.common.text.Cue;
import androidx.media3.ui.SubtitleView;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.function.IntConsumer;

/** The same resizable, scrollable Android sheet is opened from both player UIs. */
@androidx.annotation.OptIn(markerClass=androidx.media3.common.util.UnstableApi.class)
final class CaptionMenu {
    private static final int INK=0xfff4f6fc,HINT=0xffabb5c6,ACCENT=0xff90bfff,PANEL=0xff191e28,CHIP=0xff2a3140;
    private final CaptionSession session;
    private final MainActivity owner;
    private final Dialog dialog;
    private final LinearLayout content;
    private final TextView textTrack,audioTrack,sync;
    private final TextView[] edges=new TextView[CaptionSession.EDGES.length];
    private final View[] colors=new View[CaptionSession.COLORS.length];
    private final SubtitleView sample;
    private AlertDialog picker;

    CaptionMenu(CaptionSession s) {
        session=s;
        owner=s.owner;
        dialog=new Dialog(owner,android.R.style.Theme_Material_Dialog_NoActionBar);
        LinearLayout panel=column();
        panel.setBackground(shape(PANEL,20));
        LinearLayout header=row();
        header.setPadding(dp(20),dp(6),dp(8),dp(6));
        TextView heading=label("자막 및 오디오",19,INK);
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
        textTrack=trackRow("자막",C.TRACK_TYPE_TEXT);
        TextView file=action("외부 자막 열기",()->{dismiss();owner.pickCaption();});
        file.setBackground(shape(CHIP,10));
        content.addView(file,-1,dp(44));
        audioTrack=trackRow("오디오",C.TRACK_TYPE_AUDIO);
        content.addView(divider(),-1,dp(1));

        LinearLayout timing=row();
        fill(timing,label("자막 싱크",15,INK),48);
        sync=action("",()->{session.changeDelay(0);refresh();});
        sync.setContentDescription("자막 싱크 초기화");
        timing.addView(sync,dp(98),dp(48));
        content.addView(timing);
        LinearLayout steps=row();
        for(int delta:new int[]{-1000,-100,100,1000}) {
            String name=(delta<0?"−":"+")+(Math.abs(delta)==100?"0.1초":"1초");
            TextView button=action(name,()->{session.changeDelay(session.delay+delta);refresh();});
            button.setBackground(shape(CHIP,9));
            equal(steps,button);
        }
        content.addView(steps);
        TextView help=label("− 먼저 표시    + 늦게 표시    시간 값을 눌러 초기화",12,HINT);
        help.setPadding(0,dp(8),0,dp(16));
        content.addView(help);
        content.addView(divider(),-1,dp(1));

        sample=new SubtitleView(owner);
        sample.setBackground(shape(0xff354358,10));
        sample.setCues(Collections.singletonList(new Cue.Builder().setText("자막 미리보기")
                .setLine(.5f,Cue.LINE_TYPE_FRACTION).setLineAnchor(Cue.ANCHOR_TYPE_MIDDLE).build()));
        LinearLayout.LayoutParams preview=new LinearLayout.LayoutParams(-1,dp(76));
        preview.setMargins(0,dp(16),0,dp(4));
        content.addView(sample,preview);
        slider("글자 크기",12,36,s.size,"",v->s.size=v);
        slider("자막 위치",2,80,s.position,"%",v->s.position=v);
        LinearLayout swatches=row();
        swatches.addView(label("색상",15,INK),dp(58),dp(48));
        for(int i=0;i<colors.length;i++) {
            int index=i;
            TextView dot=action("",()->{s.color=index;apply();});
            dot.setContentDescription(CaptionSession.COLOR_NAMES[i]);
            dot.setTextColor(0xff0d1830);
            dot.setTextSize(18);
            colors[i]=dot;
            LinearLayout slot=row();
            slot.setGravity(Gravity.CENTER);
            slot.addView(dot,dp(32),dp(32));
            slot.setOnClickListener(v->dot.performClick());
            fill(swatches,slot,48);
        }
        content.addView(swatches);
        LinearLayout border=row();
        border.addView(label("테두리",15,INK),dp(58),dp(48));
        for(int i=0;i<edges.length;i++) {
            int index=i;
            TextView edge=action(CaptionSession.EDGES[i],()->{s.edge=index;apply();});
            edges[i]=edge;
            equal(border,edge);
        }
        content.addView(border);
        refresh();
        stylePreview();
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
        window.setLayout(Math.min(dp(460),root.getWidth()-dp(24)),Math.min(dp(664),root.getHeight()-dp(44)));
    }

    void dismiss() {
        if(picker!=null)picker.dismiss();
        dialog.dismiss();
    }
    void refresh() {
        updateTrack(textTrack,C.TRACK_TYPE_TEXT);
        updateTrack(audioTrack,C.TRACK_TYPE_AUDIO);
        sync.setText(session.delay==0?"0.0초":String.format(Locale.ROOT,"%+.1f초",session.delay/1000f));
    }
    private void updateTrack(TextView view,int type) {
        List<CaptionSession.Choice> items=session.choices(type);
        String title=items.isEmpty()?"트랙 없음":"자동";
        for(CaptionSession.Choice choice:items)if(choice.selected) {title=choice.title;break;}
        view.setText(title);
        ((View)view.getParent()).setEnabled(!items.isEmpty());
    }
    private TextView trackRow(String name,int type) {
        LinearLayout line=row();
        line.addView(label(name,15,INK),dp(68),dp(52));
        TextView current=label("",14,ACCENT);
        current.setSingleLine(true);
        current.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        current.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        fill(line,current,52);
        TextView arrow=label("›",22,HINT);
        arrow.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        line.addView(arrow,dp(20),dp(52));
        line.setOnClickListener(v->choose(name,type));
        content.addView(line);
        return current;
    }
    private void choose(String name,int type) {
        List<CaptionSession.Choice> items=session.choices(type);
        int selected=-1;
        String[] labels=new String[items.size()];
        for(int i=0;i<labels.length;i++) {
            labels[i]=items.get(i).title;
            if(items.get(i).selected)selected=i;
        }
        picker=new AlertDialog.Builder(owner,android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(name+" 선택").setSingleChoiceItems(labels,selected,(dialog,index)->{
                    CaptionSession.Choice choice=items.get(index);
                    if(!choice.supported())return;
                    session.select(type,choice);
                    refresh();
                    dialog.dismiss();
                }).setNegativeButton("취소",null).show();
    }
    private void apply() {session.saveStyle();stylePreview();}
    private void stylePreview() {
        sample.setFixedTextSize(android.util.TypedValue.COMPLEX_UNIT_SP,session.size);
        sample.setStyle(session.captionStyle());
        for(int i=0;i<colors.length;i++) {
            ((TextView)colors[i]).setText(session.color==i?"✓":"");
            colors[i].setSelected(session.color==i);
            colors[i].setBackground(shape(CaptionSession.COLORS[i],16));
        }
        for(int i=0;i<edges.length;i++) {
            edges[i].setBackground(shape(session.edge==i?0xff125ac3:CHIP,8));
            edges[i].setTextColor(INK);
            edges[i].setSelected(session.edge==i);
        }
    }
    private void slider(String name,int min,int max,int value,String unit,IntConsumer setter) {
        LinearLayout line=row();
        line.addView(label(name,15,INK),dp(68),dp(48));
        SeekBar bar=new SeekBar(owner);
        bar.setContentDescription(name);
        bar.setMax(max-min);
        bar.setProgress(value-min);
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(ACCENT));
        bar.setThumbTintList(android.content.res.ColorStateList.valueOf(ACCENT));
        fill(line,bar,48);
        TextView number=label(value+unit,14,ACCENT);
        number.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        line.addView(number,dp(42),dp(48));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar view,int n,boolean user) {
                if(!user)return;
                setter.accept(min+n);
                number.setText(owner.getString(R.string.caption_value,min+n,unit));
                apply();
            }
            @Override public void onStartTrackingTouch(SeekBar view) {}
            @Override public void onStopTrackingTouch(SeekBar view) {}
        });
        content.addView(line);
    }
    private int dp(int n) {return Math.round(n*owner.getResources().getDisplayMetrics().density);}
    private LinearLayout column() {
        LinearLayout result=new LinearLayout(owner);
        result.setOrientation(LinearLayout.VERTICAL);
        return result;
    }
    private LinearLayout row() {
        LinearLayout result=new LinearLayout(owner);
        result.setGravity(Gravity.CENTER_VERTICAL);
        return result;
    }
    private void fill(LinearLayout row,View v,int h) {row.addView(v,new LinearLayout.LayoutParams(0,dp(h),1));}
    private void equal(LinearLayout row,View v) {
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(44),1);
        lp.setMargins(dp(2),0,dp(2),0);
        row.addView(v,lp);
    }
    private TextView label(String text,int size,int color) {
        TextView v=new TextView(owner);
        v.setText(text);v.setTextColor(color);v.setTextSize(size);
        v.setGravity(Gravity.CENTER_VERTICAL);
        return v;
    }
    private TextView action(String text,Runnable pressed) {
        TextView v=label(text,14,ACCENT);
        v.setGravity(Gravity.CENTER);v.setFocusable(true);
        v.setOnClickListener(button->pressed.run());
        return v;
    }
    private View divider() {
        View line=new View(owner);
        line.setBackgroundColor(0xff343e4f);
        return line;
    }
    private GradientDrawable shape(int color,int radius) {
        GradientDrawable box=new GradientDrawable();
        box.setCornerRadius(dp(radius));box.setColor(color);
        return box;
    }
}
