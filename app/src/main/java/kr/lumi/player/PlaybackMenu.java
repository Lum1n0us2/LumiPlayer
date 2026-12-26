package kr.lumi.player;

import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.text.format.DateUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;
import java.util.UUID;
import java.util.function.IntConsumer;
import kr.lumi.player.Bookmarks.Mark;

/** Playback tools shared by WebView and the fallback player. Times are in media milliseconds. */
final class PlaybackMenu extends PlayerSheet {
    private static final String[] MODES={"한 편만 재생","연속 재생","한 편 반복","전체 반복","랜덤 재생"};
    private static final int[] MINUTES={0,1,5,10,15,30,45,60,90,120};
    private final PlaybackService service;
    private final SharedPreferences options;
    private QueueDialog queueDialog;
    private final TextView queue,mode,speed,timer,range,buttonB,clear,time;
    private static final int PAGE=12;
    private final String id;
    private final boolean temporary;
    private final Bookmarks marks;
    private int page;
    private boolean showing,capturing;
    private final LinearLayout saved;
    private final Runnable tick=this::updateTime;

    PlaybackMenu(MainActivity owner,PlaybackService service,SharedPreferences options) {
        super(owner,"재생 옵션",620);
        this.service=service;
        this.options=options;
        id=service.id();
        temporary=service.temporary();
        marks=temporary?Bookmarks.temporary(service.temporaryMarks):Bookmarks.read(options,id);
        queue=choice("재생 대기열",()->queueDialog=new QueueDialog(this,service));
        queue.setSingleLine();
        queue.setEllipsize(android.text.TextUtils.TruncateAt.END);
        mode=choice("재생 방식",()->choose("재생 방식",MODES,service.mode(),service::mode));
        if(service.privatePlayback()) {
            ((LinearLayout)queue.getParent()).setVisibility(android.view.View.GONE);
            ((LinearLayout)mode.getParent()).setVisibility(android.view.View.GONE);
        }
        speed=choice("재생 속도",this::chooseSpeed);
        timer=choice("취침 타이머",this::chooseTimer);
        content.addView(action("새 조작 화면 체험",()->TrialScreens.player(this,service)),-1,-2);
        actionRows(content,new TextView[]{
                chip("장면 저장",()->{dismiss();owner.command("capture",0);}),
                chip("재생 정보",()->{dismiss();owner.command("info",0);})});
        content.addView(divider(),-1,dp(1));

        LinearLayout title=row();
        fill(title,label("A–B 구간 반복",15,INK),48);
        time=label("",14,HINT);
        title.addView(time);
        content.addView(title);
        TextView buttonA=chip("A 시작",this::setA);
        buttonB=chip("B 끝",this::setB);
        clear=chip("해제",()->{service.clearLoop();refresh();});
        buttonA.setContentDescription("구간 반복 시작 지점 설정");
        buttonB.setContentDescription("구간 반복 끝 지점 설정");
        clear.setContentDescription("구간 반복 해제");
        actionRows(content,new TextView[]{buttonA,buttonB,clear});
        range=label("",13,HINT);
        range.setPadding(0,dp(9),0,dp(15));
        content.addView(range);
        content.addView(divider(),-1,dp(1));

        LinearLayout header=row();
        fill(header,label(temporary?"임시 북마크":"북마크",15,INK),52);
        TextView add=action("＋ 현재 위치 추가",this::addBookmark);
        add.setContentDescription("현재 위치에 북마크 추가");
        add.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        header.addView(add,new LinearLayout.LayoutParams(0,-2,2));
        content.addView(header);
        saved=column();
        content.addView(saved);
        showBookmarks();
        refresh();
    }

    @Override void dismiss() {
        showing=false;
        if(queueDialog!=null)queueDialog.dismiss();
        super.dismiss();
    }
    @Override void show(Runnable done) {
        showing=true;
        super.show(()->{showing=false;content.removeCallbacks(tick);done.run();});
        updateTime();
    }
    private void updateTime() {
        long left=service.sleepRemaining();
        timer.setText(left>0?DateUtils.formatElapsedTime((left+999)/1000)+" 남음":"꺼짐");
        time.setText(stamp(service.framePosition()));
        content.postDelayed(tick,500);
    }
    private TextView choice(String name,Runnable open) {
        LinearLayout line=row();
        button(line,open);
        line.addView(label(name,15,INK),dp(100),-2);
        TextView value=label("",14,ACCENT);
        value.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        fill(line,value,52);
        TextView arrow=label("›",22,HINT);
        arrow.setImportantForAccessibility(android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        arrow.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        line.addView(arrow,dp(20),dp(52));
        content.addView(line);
        return value;
    }
    private TextView chip(String name,Runnable press) {
        TextView button=action(name,press);
        button.setBackground(shape(CHIP,9));
        return button;
    }
    private void choose(String title,String[] labels,int selected,IntConsumer pick) {
        picker=new AlertDialog.Builder(owner,android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(title).setSingleChoiceItems(labels,selected,(d,i)->{
                    pick.accept(i);
                    refresh();
                    d.dismiss();
                }).setNegativeButton("취소",null).show();
    }
    private static String rate(float value) {
        return (value==(int)value?Integer.toString((int)value):Float.toString(value))+"×";
    }
    private void chooseSpeed() {
        String[] labels=new String[16];
        int selected=-1;
        for(int i=0;i<labels.length;i++) {
            float value=(i+1)*.25f;
            labels[i]=rate(value);
            if(value==service.speed())selected=i;
        }
        choose("재생 속도",labels,selected,i->service.setSpeed((i+1)*.25f));
    }
    private void chooseTimer() {
        String[] labels=new String[MINUTES.length];
        labels[0]="끄기";
        for(int i=1;i<labels.length;i++)labels[i]=MINUTES[i]+"분";
        choose("취침 타이머",labels,service.sleepRemaining()>0?-1:0,i->service.sleepTimer(MINUTES[i]));
    }
    void refresh() {
        String next=service.nextInQueue();
        int count=service.activeOrder().size();
        queue.setText(next==null?String.format(java.util.Locale.KOREA,"%d개",count)
                :String.format(java.util.Locale.KOREA,"%d개  ·  다음 %s",count,owner.videoTitle(next)));
        mode.setText(MODES[service.mode()]);
        speed.setText(rate(service.speed()));
        int a=service.pointA(),b=service.pointB();
        buttonB.setEnabled(a>=0 && b<0);
        clear.setEnabled(a>=0);
        buttonB.setAlpha(buttonB.isEnabled()?1f:.4f);
        clear.setAlpha(clear.isEnabled()?1f:.4f);
        range.setText(a<0?"시작할 지점에서 A를 누르세요.":b<0?
                "A  "+precise(a)+"   ·   끝낼 지점에서 B를 누르세요.":precise(a)+"  –  "+precise(b)+"  반복 중");
    }
    private void setA() {
        if(!service.startLoop()) {toast("영상 끝에서 0.5초 이상 앞선 위치를 고르세요");return;}
        toast("A 지점 저장 · 끝낼 지점에서 B를 누르세요");
        dismiss();
    }
    private void setB() {
        if(!service.endLoop()) {toast("A보다 0.5초 이상 뒤에서 B를 누르세요");return;}
        toast("A–B 구간을 반복합니다");
        dismiss();
    }

    private static String stamp(int ms) {return DateUtils.formatElapsedTime(ms/1000);}
    private void toast(String text) {Toast.makeText(owner,text,Toast.LENGTH_SHORT).show();}
    private static String precise(int ms) {return stamp(ms)+String.format(Locale.ROOT,".%03d",ms%1000);}

    private boolean sameSession() {
        return owner.canCapture() && service.ready() && temporary==service.temporary() && id.equals(service.id());
    }
    void returnFromTrial() {
        if(!showing)return;
        if(!sameSession()) {dismiss();return;}
        restoreAfterTrial();
        refresh();
    }
    java.util.List<Mark> trialMarks() {return new java.util.ArrayList<>(marks.entries.values());}
    void editTrialMark(Mark mark) {edit(mark,false,false,null);}

    void addBookmark() {
        if(capturing || !sameSession())return;
        if(service.framePending()) {toast("프레임 이동이 끝난 뒤 다시 시도하세요.");return;}
        int position=service.framePosition();
        if(service.ended() || position<0 || position>=service.duration()) {
            toast("영상이 끝나기 전의 위치를 고르세요.");return;
        }
        Mark previous=marks.sameSecond(position);
        if(previous!=null) {edit(previous,false,true,null);return;}
        if(temporary || service.captureProtected()) {
            edit(new Mark(position,"","",""),true,false,null);
            return;
        }
        boolean resume=service.playing();
        if(resume)service.pause();
        int ms=service.framePosition();
        Mark nearby=marks.sameSecond(ms);
        if(nearby!=null || ms<0 || ms>=service.duration()) {
            if(resume && sameSession())service.play();
            if(nearby!=null)edit(nearby,false,true,null);
            return;
        }
        capturing=true;
        owner.captureBookmark(image->{
            capturing=false;
            if(!sameSession())return;
            // A queued renderer frame can land between pause() and PixelCopy.
            int displayed=image==null?ms:service.framePosition();
            Mark existing=marks.sameSecond(displayed);
            if(resume && !service.playing())service.play();
            if(!showing || picker!=null && picker.isShowing())return;
            if(existing!=null)edit(existing,false,true,null);
            else if(displayed>=0 && displayed<service.duration())
                edit(new Mark(displayed,"","",""),true,false,service.captureProtected()?null:image);
        });
    }

    private EditText input(String hint,String value,int limit,boolean multiline) {
        EditText field=new EditText(owner);
        field.setHint(hint);
        field.setTextColor(INK);
        field.setHintTextColor(HINT);
        field.setTextSize(16);
        field.setMinimumHeight(dp(48));
        field.setSaveEnabled(false);
        field.setInputType(InputType.TYPE_CLASS_TEXT | (multiline?InputType.TYPE_TEXT_FLAG_MULTI_LINE:0));
        field.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(limit)});
        field.setText(value);
        if(multiline)field.setMinLines(2);
        else field.setSingleLine();
        return field;
    }

    private void edit(Mark mark,boolean adding,boolean sameSecond,Bitmap image) {
        if(!sameSession())return;
        ScrollView scroll=new ScrollView(owner);
        scroll.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        LinearLayout fields=column();
        fields.setPadding(dp(20),dp(8),dp(20),dp(4));
        scroll.addView(fields);
        if(sameSecond)fields.addView(label("같은 초에 저장한 북마크입니다. 기존 위치를 유지합니다.",14,HINT));
        if(temporary)fields.addView(label("이번 재생에만 유지됩니다.",14,HINT));
        if(!temporary && !service.captureProtected()) {
            ImageView preview=preview(mark,image);
            fields.addView(preview,-1,dp(108));
        }
        EditText name=input("이름",mark.name,Bookmarks.NAME_LIMIT,false);
        EditText memo=input("메모",mark.memo,Bookmarks.MEMO_LIMIT,true);
        fields.addView(name);
        fields.addView(memo);
        picker=new AlertDialog.Builder(owner,android.R.style.Theme_Material_Dialog_Alert)
                .setTitle((adding?"북마크 추가":"북마크 편집")+" · "+precise(mark.ms))
                .setView(scroll).setNegativeButton("취소",null).setPositiveButton("저장",null).create();
        picker.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        picker.show();
        picker.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            if(!sameSession())return;
            String title=name.getText().toString().trim(),note=memo.getText().toString();
            if(!Bookmarks.valid(title,note)) {toast("이름과 메모에 사용할 수 없는 문자가 있습니다.");return;}
            boolean cache=image!=null && !temporary && !service.captureProtected();
            String token=cache?UUID.randomUUID().toString():mark.preview;
            marks.entries.put(mark.ms,new Mark(mark.ms,title,note,token));
            page=marks.entries.headMap(mark.ms).size()/PAGE;
            persist();
            if(cache)BookmarkCache.save(owner,token,image);
            picker.dismiss();
            showBookmarks();
            toast(precise(mark.ms)+" 북마크를 저장했습니다.");
        });
    }
    private ImageView preview(Mark mark,Bitmap image) {
        ImageView preview=new ImageView(owner);
        preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        preview.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        if(image!=null)preview.setImageBitmap(image);
        else {
            preview.setVisibility(View.GONE);
            if(!temporary && !service.captureProtected())BookmarkCache.load(preview,mark.preview);
        }
        return preview;
    }
    private void persist() {
        if(temporary)marks.saveTemporary(service.temporaryMarks);
        else synchronized(VideoState.class) {
            SharedPreferences.Editor edit=options.edit();
            marks.stage(edit,id);
            edit.apply();
        }
        TrialScreens.rowsChanged(owner);
    }

    private void showBookmarks() {
        saved.removeAllViews();
        int total=marks.entries.size();
        if(total==0) {saved.addView(label("저장한 위치가 여기에 표시됩니다.",13,HINT),-1,-2);return;}
        page=Math.min(page,(total-1)/PAGE);
        int i=0;
        for(Mark mark:marks.entries.values()) {
            if(i++<page*PAGE)continue;
            if(i>(page+1)*PAGE)break;
            LinearLayout line=row();
            String time=precise(mark.ms);
            LinearLayout detail=column();
            detail.setPadding(dp(8),dp(6),0,dp(6));
            if(!mark.name.isEmpty())detail.addView(summary(mark.name,15,INK,2));
            detail.addView(label(time,14,ACCENT));
            if(!mark.memo.isEmpty())detail.addView(summary(mark.memo,13,HINT,2));
            line.addView(preview(mark,null),dp(76),dp(50));
            fill(line,detail,52);
            button(line,()->{if(sameSession())service.seek(mark.ms);dismiss();});
            line.setContentDescription(mark.name+" "+time+"로 이동 "+mark.memo);
            saved.addView(line);
            TextView a=chip("A 시작",()->fromBookmark(mark,true));
            TextView b=chip("B 끝",()->fromBookmark(mark,false));
            TextView edit=chip("편집",()->edit(mark,false,false,null));
            TextView remove=chip("삭제",()->confirmRemove(mark));
            a.setContentDescription(time+"을 구간 반복 시작점으로 지정");
            b.setContentDescription(time+"을 구간 반복 끝점으로 지정");
            edit.setContentDescription(time+" 북마크 편집");
            remove.setContentDescription(time+" 북마크 삭제");
            actionRows(saved,new TextView[]{a,b,edit,remove});
            saved.addView(divider(),-1,dp(1));
        }
        if(total>PAGE) {
            LinearLayout pages=row();
            TextView previous=action("이전",()->{page--;showBookmarks();});
            TextView next=action("다음",()->{page++;showBookmarks();});
            previous.setEnabled(page>0);
            next.setEnabled((page+1)*PAGE<total);
            TextView count=label((page+1)+" / "+((total+PAGE-1)/PAGE),14,HINT);
            count.setGravity(Gravity.CENTER);
            equal(pages,previous);
            equal(pages,count);
            equal(pages,next);
            saved.addView(pages);
        }
    }
    private TextView summary(String text,int size,int color,int lines) {
        TextView value=label(text,size,color);
        value.setMaxLines(lines);
        value.setEllipsize(TextUtils.TruncateAt.END);
        return value;
    }
    private void fromBookmark(Mark mark,boolean start) {
        if(!sameSession())return;
        String error=Bookmarks.loopError(start,mark.ms,service.duration(),service.pointA(),service.pointB());
        if(error!=null) {toast(error);return;}
        if(!(start?service.setLoopStart(mark.ms):service.setLoopEnd(mark.ms))) {
            toast("지금은 구간을 지정할 수 없습니다.");return;
        }
        refresh();
        if(service.pointB()<0)toast("A 시작점을 지정했습니다. B 끝점을 선택하세요.");
        else {toast("A–B 구간을 반복합니다.");dismiss();}
    }
    private void confirmRemove(Mark mark) {
        picker=new AlertDialog.Builder(owner,android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(precise(mark.ms)+" 북마크를 삭제할까요?")
                .setNegativeButton("취소",null).setPositiveButton("삭제",(d,i)->{
                    if(!sameSession())return;
                    marks.entries.remove(mark.ms);
                    persist();
                    if(!temporary && !mark.preview.isEmpty())BookmarkCache.changed(options);
                    showBookmarks();
                }).show();
    }
}
