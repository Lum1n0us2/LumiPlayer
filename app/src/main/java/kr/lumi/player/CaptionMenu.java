package kr.lumi.player;

import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.media3.common.C;
import androidx.media3.common.text.Cue;
import androidx.media3.ui.SubtitleView;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.function.IntConsumer;

/** Shared by both player UIs. Track choices and timing belong to the current video. */
@androidx.annotation.OptIn(markerClass=androidx.media3.common.util.UnstableApi.class)
final class CaptionMenu extends PlayerSheet {
    private final CaptionSession session;
    private final CaptionAppearance appearance;
    private final TextView textTrack,audioTrack,language,sync,audioSync,font,restore,imageHint;
    private final LinearLayout linked,audioTiming,styleControls;
    private final SeekBar audioBar;
    private final TextView[] edges=new TextView[CaptionAppearance.EDGES.length];
    private final TextView[] colors=new TextView[CaptionAppearance.COLORS.length];
    private final SubtitleView sample;
    private final StyleSlider size,position,transparency;

    CaptionMenu(CaptionSession s) {
        super(s.owner,"자막 및 오디오",664);
        session=s;
        appearance=s.appearance;
        textTrack=choice(content,"자막",()->chooseTrack("자막",C.TRACK_TYPE_TEXT));
        language=choice(content,"선호 언어",this::chooseLanguage);

        LinearLayout files=row();
        CheckBox remember=new CheckBox(owner);
        remember.setText("이 연결 기억");
        remember.setTextSize(14);
        remember.setTextColor(INK);
        remember.setButtonTintList(ColorStateList.valueOf(ACCENT));
        remember.setEnabled(s.canRemember());
        remember.setAlpha(remember.isEnabled()?1f:.45f);
        TextView file=action("외부 자막 열기",()->{dismiss();owner.pickCaption(remember.isChecked());});
        file.setBackground(shape(CHIP,10));
        equal(files,file);
        equal(files,remember);
        content.addView(files);
        if(!s.canRemember())hint("한 번 연 영상에는 이번 재생에만 자막을 적용합니다.");
        linked=row();
        fill(linked,label("이 영상에 연결된 외부 자막",13,HINT),48);
        linked.addView(action("연결 해제",this::unlink),dp(80),-2);
        content.addView(linked);
        hint("SRT, SMI, ASS, VTT, SSA의 대사와 줄바꿈, 표시 시간을 지원합니다. 파일의 글꼴이나 애니메이션 효과는 적용되지 않습니다.");
        sync=timing(content,"자막 싱크",()->s.changeDelay(0));
        int[] offsets={-1000,-100,100,1000};
        TextView[] steps=new TextView[offsets.length];
        for(int i=0;i<offsets.length;i++) {
            int delta=offsets[i];
            steps[i]=step(delta,false,()->s.changeDelay(s.delay+delta));
        }
        actionRows(content,steps);
        hint("− 먼저 표시    + 늦게 표시");
        content.addView(divider(),-1,dp(1));

        audioTrack=choice(content,"오디오",()->chooseTrack("오디오",C.TRACK_TYPE_AUDIO));
        audioTiming=column();
        audioSync=timing(audioTiming,"음성 지연",()->s.changeAudioDelay(0));
        LinearLayout adjust=row();
        adjust.addView(step(-100,true,()->s.changeAudioDelay(s.audioDelay()-100)),dp(60),-2);
        audioBar=bar("음성 지연",100);
        audioBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            private boolean dragging;
            @Override public void onProgressChanged(SeekBar view,int n,boolean user) {
                if(!user)return;
                if(dragging)audioSync.setText(seconds((n-50)*100));
                else commit(n);
            }
            @Override public void onStartTrackingTouch(SeekBar view) {dragging=true;}
            @Override public void onStopTrackingTouch(SeekBar view) {
                dragging=false;
                commit(view.getProgress());
            }
            private void commit(int n) {
                session.changeAudioDelay((n-50)*100);
                refresh();
            }
        });
        fill(adjust,audioBar,48);
        adjust.addView(step(100,true,()->s.changeAudioDelay(s.audioDelay()+100)),dp(60),-2);
        audioTiming.addView(adjust);
        content.addView(audioTiming);
        hint("− 먼저 재생    + 늦게 재생    최대 5초");
        content.addView(divider(),-1,dp(1));

        LinearLayout heading=row();
        fill(heading,label("자막 모양",15,INK),52);
        restore=action("기본값 복원",()->{appearance.reset();apply();});
        heading.addView(restore,dp(90),-2);
        content.addView(heading);
        imageHint=hint("이미지 자막은 모양과 위치를 바꿀 수 없습니다.");
        styleControls=column();
        sample=new SubtitleView(owner);
        GradientDrawable backdrop=new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xff687f96,0xff304562});
        backdrop.setCornerRadius(dp(10));
        sample.setBackground(backdrop);
        sample.setCues(Collections.singletonList(new Cue.Builder().setText("자막 미리보기").build()));
        styleControls.addView(sample,-1,dp(124));
        font=choice(styleControls,"글꼴",()->choose("글꼴",CaptionAppearance.FONTS,appearance.font,
                index->{appearance.font=index;apply();}));
        size=new StyleSlider("글자 크기",12,36,"",v->appearance.size=v);
        position=new StyleSlider("자막 위치",2,80,"%",v->appearance.position=v);
        transparency=new StyleSlider("배경 투명도",0,100,"%",v->appearance.transparency=v);
        View[] swatches=new View[colors.length];
        styleControls.addView(label("색상",15,INK));
        for(int i=0;i<colors.length;i++) {
            int index=i;
            TextView dot=label("",18,0xff0d1830);
            dot.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP,18);
            dot.setGravity(Gravity.CENTER);
            dot.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            dot.setBackground(shape(CaptionAppearance.COLORS[i],16));
            colors[i]=dot;
            LinearLayout slot=row();
            slot.setGravity(Gravity.CENTER);
            slot.addView(dot,dp(32),dp(32));
            slot.setContentDescription("자막 색상 "+CaptionAppearance.COLOR_NAMES[i]);
            button(slot,()->{appearance.color=index;apply();});
            swatches[i]=slot;
        }
        actionRows(styleControls,swatches);
        styleControls.addView(label("테두리",15,INK));
        for(int i=0;i<edges.length;i++) {
            int index=i;
            TextView edge=action(CaptionAppearance.EDGES[i],()->{appearance.edge=index;apply();});
            edge.setTextColor(INK);
            edge.setContentDescription("자막 테두리 "+CaptionAppearance.EDGES[i]);
            edges[i]=edge;
        }
        actionRows(styleControls,edges);
        content.addView(styleControls);
        refresh();
        stylePreview();
    }

    void refresh() {
        updateTrack(textTrack,C.TRACK_TYPE_TEXT);
        updateTrack(audioTrack,C.TRACK_TYPE_AUDIO);
        language.setText(languageName(session.preferredLanguage()));
        linked.setVisibility(session.linked()?View.VISIBLE:View.GONE);
        sync.setText(seconds(session.delay));
        audioSync.setText(seconds(session.audioDelay()));
        audioBar.setProgress(50+session.audioDelay()/100);
        describeValue(audioBar,"음성 지연",audioSync.getText());
        enable(audioTiming,((View)audioTrack.getParent()).isEnabled());
        boolean image=session.imageTrack();
        imageHint.setVisibility(image?View.VISIBLE:View.GONE);
        enable(restore,!image);
        enable(styleControls,!image);
    }

    private void enable(View view,boolean enabled) {
        view.setAlpha(enabled?1f:.4f);
        setEnabled(view,enabled);
    }
    private void setEnabled(View view,boolean enabled) {
        view.setEnabled(enabled);
        if(view instanceof ViewGroup group)
            for(int i=0;i<group.getChildCount();i++)setEnabled(group.getChildAt(i),enabled);
    }

    private TextView hint(String text) {
        TextView help=label(text,12,HINT);
        help.setPadding(0,dp(8),0,dp(12));
        content.addView(help);
        return help;
    }
    private static String seconds(int ms) {
        return ms==0?"0.0초":String.format(Locale.ROOT,"%+.1f초",ms/1000f);
    }
    private TextView step(int delta,boolean audio,Runnable change) {
        String duration=Math.abs(delta)==100?"0.1초":"1초";
        TextView button=action((delta<0?"−":"+")+duration,()->{change.run();refresh();});
        button.setContentDescription((audio?"음성 ":"자막 ")+duration+(delta<0?" 먼저 ":" 늦게 ")+(audio?"재생":"표시"));
        button.setBackground(shape(CHIP,9));
        return button;
    }
    private TextView timing(LinearLayout parent,String name,Runnable reset) {
        LinearLayout line=row();
        fill(line,label(name,15,INK),48);
        TextView current=label("",15,INK);
        current.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        line.addView(current,dp(80),-2);
        TextView clear=action("초기화",()->{reset.run();refresh();});
        clear.setContentDescription(name+" 초기화");
        line.addView(clear,dp(64),-2);
        parent.addView(line);
        return current;
    }
    private TextView choice(LinearLayout parent,String name,Runnable open) {
        LinearLayout line=row();
        button(line,open);
        line.addView(label(name,15,INK),dp(82),-2);
        TextView current=label("",14,ACCENT);
        current.setSingleLine(true);
        current.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        current.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        fill(line,current,52);
        TextView arrow=label("›",22,HINT);
        arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        arrow.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        line.addView(arrow,dp(20),dp(52));
        parent.addView(line);
        return current;
    }

    private void updateTrack(TextView view,int type) {
        List<CaptionSession.Choice> items=session.choices(type);
        String title=items.isEmpty()?"트랙 없음":"자동";
        for(CaptionSession.Choice choice:items)if(choice.selected) {title=choice.title;break;}
        view.setText(title);
        enable((View)view.getParent(),!items.isEmpty());
    }
    private void chooseTrack(String name,int type) {
        List<CaptionSession.Choice> items=session.choices(type);
        int selected=-1;
        String[] labels=new String[items.size()];
        for(int i=0;i<labels.length;i++) {
            labels[i]=items.get(i).title;
            if(items.get(i).selected)selected=i;
        }
        AlertDialog.Builder builder=new AlertDialog.Builder(owner,android.R.style.Theme_Material_Dialog_Alert);
        ArrayAdapter<String> adapter=new ArrayAdapter<>(builder.getContext(),android.R.layout.select_dialog_singlechoice,labels) {
            @Override public boolean areAllItemsEnabled(){return false;}
            @Override public boolean isEnabled(int position){return items.get(position).supported();}
            @Override public View getView(int position,View recycled,ViewGroup parent) {
                View view=super.getView(position,recycled,parent);
                view.setEnabled(isEnabled(position));
                return view;
            }
        };
        picker=builder.setTitle(name+" 선택").setSingleChoiceItems(adapter,selected,(dialog,index)->{
            session.select(type,items.get(index));
            refresh();
            dialog.dismiss();
        }).setNegativeButton("취소",null).show();
    }
    private static String languageName(String tag) {
        return tag.isEmpty()?"설정 안 함":Locale.forLanguageTag(tag).getDisplayLanguage(Locale.KOREAN);
    }
    private void chooseLanguage() {
        List<String> tags=new ArrayList<>();
        Collections.addAll(tags,"","ko","en","ja","zh");
        for(String tag:Locale.getISOLanguages())if(!tags.contains(tag))tags.add(tag);
        Collator sort=Collator.getInstance(Locale.KOREAN);
        tags.subList(5,tags.size()).sort((a,b)->sort.compare(languageName(a),languageName(b)));
        String[] names=new String[tags.size()];
        for(int i=0;i<names.length;i++)names[i]=languageName(tags.get(i));
        choose("선호 언어",names,tags.indexOf(session.preferredLanguage()),i->session.preferredLanguage(tags.get(i)));
    }
    private void choose(String title,String[] names,int selected,IntConsumer setter) {
        picker=new AlertDialog.Builder(owner,android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(title).setSingleChoiceItems(names,selected,(dialog,index)->{
                    setter.accept(index);
                    refresh();
                    dialog.dismiss();
                }).setNegativeButton("취소",null).show();
    }
    private void unlink() {
        picker=new AlertDialog.Builder(owner,android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("이 영상의 자막 연결을 해제할까요?")
                .setMessage("자막 파일과 다른 영상의 연결은 유지됩니다.")
                .setNegativeButton("취소",null).setPositiveButton("연결 해제",(d,i)->{
                    session.unlink();
                    refresh();
                }).show();
    }

    private void apply() {
        appearance.save();
        session.style();
        stylePreview();
    }
    private void stylePreview() {
        appearance.apply(sample,false);
        font.setText(CaptionAppearance.FONTS[appearance.font]);
        size.update(appearance.size);
        position.update(appearance.position);
        transparency.update(appearance.transparency);
        for(int i=0;i<colors.length;i++) {
            colors[i].setText(appearance.color==i?"✓":"");
            ((View)colors[i].getParent()).setSelected(appearance.color==i);
        }
        for(int i=0;i<edges.length;i++) {
            edges[i].setBackground(shape(appearance.edge==i?0xff125ac3:CHIP,8));
            edges[i].setSelected(appearance.edge==i);
        }
    }
    private SeekBar bar(String name,int max) {
        SeekBar bar=new SeekBar(owner);
        bar.setContentDescription(name);
        bar.setMax(max);
        bar.setKeyProgressIncrement(1);
        bar.setProgressTintList(ColorStateList.valueOf(ACCENT));
        bar.setThumbTintList(ColorStateList.valueOf(ACCENT));
        return bar;
    }
    private static void describeValue(SeekBar bar,String name,CharSequence value) {
        if(android.os.Build.VERSION.SDK_INT>=30)bar.setStateDescription(value);
        else bar.setContentDescription(name+" "+value);
    }
    private final class StyleSlider {
        private final int min;
        private final String name,unit;
        private final SeekBar bar;
        private final TextView number;

        StyleSlider(String name,int min,int max,String unit,IntConsumer setter) {
            this.name=name;
            this.min=min;
            this.unit=unit;
            LinearLayout line=row();
            line.addView(label(name,15,INK),dp(86),-2);
            bar=bar(name,max-min);
            fill(line,bar,48);
            number=label("",14,ACCENT);
            number.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
            line.addView(number,dp(46),-2);
            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar view,int n,boolean user) {
                    if(!user)return;
                    setter.accept(min+n);
                    apply();
                }
                @Override public void onStartTrackingTouch(SeekBar view) {}
                @Override public void onStopTrackingTouch(SeekBar view) {}
            });
            styleControls.addView(line);
        }
        void update(int value) {
            bar.setProgress(value-min);
            number.setText(owner.getString(R.string.caption_value,value,unit));
            describeValue(bar,name,number.getText());
        }
    }
}
