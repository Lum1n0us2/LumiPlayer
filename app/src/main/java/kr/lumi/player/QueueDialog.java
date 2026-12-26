package kr.lumi.player;

import android.app.AlertDialog;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.DragEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewConfiguration;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Recycle rows for long queues. A cancelled drag never modifies playback order. */
final class QueueDialog extends BaseAdapter {
    private final PlaybackMenu menu;
    private final PlaybackService service;
    private final MainActivity owner;
    private final AlertDialog dialog;
    private AlertDialog choices;
    private List<String> ids;
    private final ListView list;
    private int from=-1,hover=-1,scroll;
    private final Runnable step=new Runnable() {
        @Override public void run() {
            if(scroll==0 || from<0)return;
            list.scrollListBy(scroll);
            list.postDelayed(this,30);
        }
    };

    QueueDialog(PlaybackMenu menu,PlaybackService service) {
        this.menu=menu;
        this.service=service;
        owner=menu.owner;
        ids=service.activeOrder();
        AlertDialog.Builder panel=builder().setTitle(title()).setAdapter(this,null).setPositiveButton("완료",null);
        if(!service.temporary())panel.setNeutralButton("＋ 영상 추가",null);
        dialog=panel.show();
        list=dialog.getListView();
        list.setOnItemClickListener((p,v,i,id)->actions(ids.get(i),true));
        list.setOnItemLongClickListener((p,v,i,id)->drag(v,i));
        list.setOnDragListener((v,event)->dragEvent(event));
        list.setSelection(Math.max(0,ids.indexOf(service.id())));
        if(!service.temporary())dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->pickVideo());
        dialog.setOnDismissListener(d->{
            clearDrag();
            if(choices!=null)choices.dismiss();
            if(service.ready())menu.refresh();
        });
    }

    void dismiss() {
        if(choices!=null)choices.dismiss();
        dialog.dismiss();
    }

    private AlertDialog.Builder builder() {
        return new AlertDialog.Builder(owner,android.R.style.Theme_Material_Dialog_Alert);
    }
    private String title() {return "재생 대기열 · "+ids.size()+"개";}
    private void refresh() {
        ids=service.activeOrder();
        dialog.setTitle(title());
        notifyDataSetChanged();
    }

    private void pickVideo() {
        if(service.temporary())return;
        List<String> candidates=new ArrayList<>(owner.queueCandidates());
        candidates.remove(service.id());
        candidates.removeIf(key->!service.available(key));
        if(candidates.isEmpty()) {
            Toast.makeText(owner,"추가할 수 있는 동영상이 없습니다",Toast.LENGTH_SHORT).show();
            return;
        }
        String[] labels=new String[candidates.size()];
        for(int i=0;i<labels.length;i++)labels[i]=owner.videoTitle(candidates.get(i));
        choices=builder().setTitle("동영상 추가").setItems(labels,(d,i)->{
            String key=candidates.get(i);
            actions(key,ids.contains(key));
        }).setNegativeButton("취소",null).show();
    }

    private void actions(String key,boolean queued) {
        if(!service.available(key)){refresh();return;}
        if(key.equals(service.id())) {
            choices=builder().setTitle(owner.videoTitle(key))
                    .setItems(new String[]{"순서 변경","대기열에서 빼기"},(d,i)->{
                        if(i==0)choosePosition(key);
                        else remove(key);
                    })
                    .setNegativeButton("취소",null).show();
            return;
        }
        String[] actions=queued?new String[]{"바로 다음에 재생","맨 뒤에 추가","대기열에서 빼기","지금 재생","순서 변경"}
                :new String[]{"바로 다음에 재생","맨 뒤에 추가"};
        choices=builder().setTitle(owner.videoTitle(key)).setItems(actions,(d,i)->{
            if(i==2){remove(key);return;}
            if(i==3){menu.dismiss();service.selectQueued(key);return;}
            if(i==4){choosePosition(key);return;}
            service.enqueue(key,i==0);
            refresh();
            list.setSelection(ids.indexOf(key));
        }).setNegativeButton("취소",null).show();
    }

    private void remove(String key) {
        boolean playing=key.equals(service.id());
        if(playing)menu.dismiss();
        service.removeQueued(key);
        if(!playing)refresh();
    }

    @Override public int getCount() {return ids.size();}
    @Override public String getItem(int position) {return ids.get(position);}
    @Override public long getItemId(int position) {return position;}

    // Keyboard, Switch Access and TalkBack can choose an exact position without dragging.
    private void choosePosition(String key) {
        int index=ids.indexOf(key);
        if(index<0)return;
        choices=builder().setTitle("순서 변경").setSingleChoiceItems(new BaseAdapter() {
            @Override public int getCount() {return ids.size();}
            @Override public String getItem(int i) {return ids.get(i);}
            @Override public long getItemId(int i) {return i;}
            @Override public View getView(int i,View convert,ViewGroup parent) {
                TextView label=convert instanceof TextView v?v:menu.label("",15,PlayerSheet.INK);
                label.setMinHeight(menu.dp(48));
                label.setPadding(menu.dp(20),0,menu.dp(20),0);
                label.setSingleLine();
                label.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                label.setText(String.format(Locale.KOREA,"%d번째  ·  %s",i+1,owner.videoTitle(getItem(i))));
                label.setTextColor(i==index?PlayerSheet.ACCENT:PlayerSheet.INK);
                return label;
            }
        },index,(d,i)->{
            service.reorder(index,i);
            refresh();
            list.setSelection(i);
            d.dismiss();
        }).setNegativeButton("취소",null).show();
    }

    private final class Handle extends android.widget.Button {
        private final int slop=ViewConfiguration.get(owner).getScaledTouchSlop();
        private float down;
        private boolean dragging;
        int position;
        Handle() {
            super(owner);
            setBackground(null);
            setPadding(0,0,0,0);
            setText("☰");
            setTextColor(PlayerSheet.ACCENT);
            setTextSize(18);
            setOnClickListener(v->choosePosition(getItem(position)));
        }
        @Override public boolean performClick() {return super.performClick();}

        @Override public boolean onTouchEvent(MotionEvent event) {
            switch(event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> {
                    down=event.getY();
                    dragging=false;
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                case MotionEvent.ACTION_MOVE -> {
                    if(!dragging && Math.abs(event.getY()-down)>slop)
                        dragging=drag((View)getParent(),position);
                }
                case MotionEvent.ACTION_UP,MotionEvent.ACTION_CANCEL -> {
                    getParent().requestDisallowInterceptTouchEvent(false);
                    if(!dragging && event.getActionMasked()==MotionEvent.ACTION_UP)performClick();
                }
            }
            return true;
        }
    }

    private final class Row extends LinearLayout {
        final TextView status=menu.label("",12,PlayerSheet.HINT);
        final TextView name=menu.label("",15,PlayerSheet.INK);
        final Handle handle=new Handle();
        Row() {
            super(owner);
            setPadding(menu.dp(18),menu.dp(10),menu.dp(6),menu.dp(10));
            LinearLayout details=menu.column();
            details.addView(status);
            name.setSingleLine();
            name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            details.addView(name);
            menu.fill(this,details,48);
            handle.setGravity(android.view.Gravity.CENTER);
            addView(handle,menu.dp(48),menu.dp(48));
            setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        }
    }

    @Override public View getView(int position,View convert,ViewGroup parent) {
        Row row=convert instanceof Row r?r:new Row();
        String key=getItem(position);
        String title=service.available(key)?owner.videoTitle(key):"사용할 수 없는 영상";
        boolean current=key.equals(service.id());
        String state=current?"현재 영상":key.equals(service.nextInQueue())?"다음 영상":"";
        if(!service.available(key))state="파일 없음 · 건너뜀";
        row.status.setText(state.isEmpty()?String.format(Locale.KOREA,"%d",position+1)
                :String.format(Locale.KOREA,"%d  ·  %s",position+1,state));
        row.status.setTextColor(state.isEmpty()?PlayerSheet.HINT:PlayerSheet.ACCENT);
        row.name.setText(title);
        row.name.setTypeface(current?Typeface.DEFAULT_BOLD:Typeface.DEFAULT);
        row.setBackgroundColor(hover==position?0xff374861:current?PlayerSheet.CHIP:0);
        row.handle.setContentDescription(title+" 순서 변경");
        row.handle.position=position;
        return row;
    }

    private boolean drag(View row,int position) {
        if(ids.size()<2)return false;
        from=position;
        if(row.startDragAndDrop(null,new View.DragShadowBuilder(row),this,0))return true;
        clearDrag();
        return false;
    }

    private void clearDrag() {
        list.removeCallbacks(step);
        from=hover=-1;
        scroll=0;
        notifyDataSetChanged();
    }

    private boolean dragEvent(DragEvent event) {
        if(event.getLocalState()!=this)return false;
        int action=event.getAction();
        if(action==DragEvent.ACTION_DRAG_ENDED)clearDrag();
        else if(action==DragEvent.ACTION_DRAG_EXITED) {
            scroll=0;
            hover=-1;
            notifyDataSetChanged();
        } else if(action==DragEvent.ACTION_DRAG_LOCATION || action==DragEvent.ACTION_DROP) {
            int y=(int)event.getY();
            int at=list.pointToPosition(list.getWidth()/2,y);
            if(at<0)at=y<list.getHeight()/2?list.getFirstVisiblePosition():list.getLastVisiblePosition();
            if(action==DragEvent.ACTION_DROP) {
                service.reorder(from,at);
                clearDrag();
                refresh();
            } else {
                if(at!=hover){hover=at;notifyDataSetChanged();}
                int direction=y<menu.dp(32)?-1:y>list.getHeight()-menu.dp(32)?1:0;
                if(direction==0)list.removeCallbacks(step);
                else if(scroll==0)list.post(step);
                scroll=direction*menu.dp(8);
            }
        }
        return true;
    }
}
