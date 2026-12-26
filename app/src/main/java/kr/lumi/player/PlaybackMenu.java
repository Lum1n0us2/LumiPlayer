package kr.lumi.player;

import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.text.format.DateUtils;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.IntConsumer;

/** Playback tools shared by WebView and the fallback player. Times are in media milliseconds. */
final class PlaybackMenu extends PlayerSheet {
    private static final String[] MODES={"한 편만 재생","연속 재생","한 편 반복","전체 반복","랜덤 재생"};
    private static final int[] MINUTES={0,1,5,10,15,30,45,60,90,120};
    private final PlaybackService service;
    private final SharedPreferences options;
    private QueueDialog queueDialog;
    private final TextView queue,mode,speed,timer,range,buttonB,clear,time;
    private final String key;
    private final boolean temporary;
    private final TreeSet<Integer> marks=new TreeSet<>();
    private final LinearLayout saved;
    private final Runnable tick=this::updateTime;

    PlaybackMenu(MainActivity owner,PlaybackService service,SharedPreferences options) {
        super(owner,"재생 옵션",544);
        this.service=service;
        this.options=options;
        key="bookmarks:"+service.id();
        temporary=service.temporary();
        for(String value:temporary?service.temporaryMarks:options.getStringSet(key,Collections.emptySet())) {
            try {
                int mark=Integer.parseInt(value);
                if(mark>=0)marks.add(mark);
            } catch(NumberFormatException ignored) { /* Keep the remaining bookmarks usable. */ }
        }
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
        if(queueDialog!=null)queueDialog.dismiss();
        super.dismiss();
    }
    @Override void show(Runnable done) {
        super.show(()->{content.removeCallbacks(tick);done.run();});
        updateTime();
    }
    private void updateTime() {
        long left=service.sleepRemaining();
        timer.setText(left>0?DateUtils.formatElapsedTime((left+999)/1000)+" 남음":"꺼짐");
        time.setText(stamp(service.position()));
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
                "A  "+stamp(a)+"   ·   끝낼 지점에서 B를 누르세요.":stamp(a)+"  –  "+stamp(b)+"  반복 중");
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
    private void addBookmark() {
        int position=service.position();
        if(service.ended() || position>=service.duration()) {toast("영상이 끝나기 전의 위치를 고르세요");return;}
        Integer nearby=marks.floor(position/1000*1000+999);
        if(nearby!=null && nearby/1000==position/1000) {toast("이 위치에 이미 북마크가 있습니다");return;}
        marks.add(position);
        saveBookmarks();
        toast(stamp(position)+" 북마크를 추가했습니다");
    }
    private void saveBookmarks() {
        if(!service.ready() || temporary!=service.temporary() || !key.equals("bookmarks:"+service.id()))return;
        Set<String> values=new HashSet<>();
        for(int mark:marks)values.add(Integer.toString(mark));
        if(temporary) {
            service.temporaryMarks.clear();
            service.temporaryMarks.addAll(values);
        } else options.edit().putStringSet(key,values).apply();
        showBookmarks();
    }
    private void showBookmarks() {
        saved.removeAllViews();
        if(marks.isEmpty())saved.addView(label("저장한 위치가 여기에 표시됩니다.",13,HINT),-1,dp(36));
        for(int mark:marks) {
            LinearLayout line=row();
            TextView jump=action(stamp(mark),()->{service.seek(mark);dismiss();});
            jump.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
            jump.setCompoundDrawablesWithIntrinsicBounds(R.drawable.playback,0,0,0);
            jump.setCompoundDrawablePadding(dp(10));
            jump.setContentDescription(stamp(mark)+"로 이동");
            fill(line,jump,48);
            TextView remove=action("삭제",()->confirmRemove(mark));
            remove.setTextColor(HINT);
            remove.setContentDescription(stamp(mark)+" 북마크 삭제");
            line.addView(remove,dp(48),-2);
            saved.addView(line);
        }
    }
    private void confirmRemove(int mark) {
        picker=new AlertDialog.Builder(owner,android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(stamp(mark)+" 북마크를 삭제할까요?")
                .setNegativeButton("취소",null).setPositiveButton("삭제",(d,i)->{
                    marks.remove(mark);
                    saveBookmarks();
                }).show();
    }
}
