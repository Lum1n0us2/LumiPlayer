package kr.lumi.player;

import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.text.InputFilter;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

/** Shared Android picker for the WebView and the fallback library. */
final class PlaylistDialogs {
    private final MainActivity owner;
    private final SharedPreferences prefs;
    private final int theme;
    private AlertDialog active;

    PlaylistDialogs(MainActivity owner,SharedPreferences prefs,boolean dark) {
        this.owner=owner;
        this.prefs=prefs;
        theme=dark?android.R.style.Theme_Material_Dialog_Alert:android.R.style.Theme_Material_Light_Dialog_Alert;
    }
    private AlertDialog.Builder dialog(String title) {
        return new AlertDialog.Builder(owner,theme).setTitle(title);
    }
    private void message(String text) {Toast.makeText(owner,text,Toast.LENGTH_LONG).show();}
    void dismiss() {
        if(active!=null)active.dismiss();
        active=null;
    }

    void open(List<String> selection) {
        List<SavedPlaylists.Playlist> lists;
        try {lists=SavedPlaylists.read(prefs);}
        catch(IllegalStateException invalid){message(invalid.getMessage());return;}
        if(!selection.isEmpty()) {
            addTo(lists,selection);
            return;
        }
        AlertDialog.Builder builder=dialog("저장한 재생목록").setNegativeButton("닫기",null);
        if(lists.isEmpty())builder.setMessage("동영상을 길게 눌러 선택한 뒤 재생목록에 추가하세요.");
        else {
            String[] labels=new String[lists.size()];
            Set<String> visible=new HashSet<>(owner.queueCandidates());
            for(int i=0;i<labels.length;i++) {
                SavedPlaylists.Playlist list=lists.get(i);
                int count=entries(list,visible).size(),missing=count-list.playable(visible::contains).size();
                labels[i]=list.name+"  ·  "+count+"개"+(missing==0?"":"  ·  사용 불가 "+missing+"개");
            }
            builder.setItems(labels,(d,i)->details(lists.get(i)));
        }
        active=builder.show();
    }

    private void addTo(List<SavedPlaylists.Playlist> lists,List<String> ids) {
        Set<String> visible=new HashSet<>(owner.queueCandidates());
        LinkedHashMap<String,String> items=new LinkedHashMap<>();
        for(String id:ids)if(visible.contains(id))items.put(id,owner.videoTitle(id));
        if(items.isEmpty()){message("추가할 수 있는 동영상이 없습니다.");return;}
        String[] names=new String[lists.size()+1];
        names[0]="＋  새 재생목록";
        for(int i=0;i<lists.size();i++)names[i+1]=lists.get(i).name;
        active=dialog("재생목록에 추가 · "+items.size()+"개")
                .setItems(names,(d,i)->{
                    if(i==0)create(items);
                    else save(names[i],false,items);
                }).setNegativeButton("취소",null).show();
    }

    private void create(LinkedHashMap<String,String> items) {
        EditText name=new EditText(owner);
        name.setHint("재생목록 이름");
        name.setSingleLine();
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(SavedPlaylists.NAME_LIMIT)});
        int gap=Math.round(22*owner.getResources().getDisplayMetrics().density);
        AlertDialog prompt=dialog("새 재생목록").setPositiveButton("저장",null)
                .setNegativeButton("취소",null).create();
        prompt.setView(name,gap,gap/2,gap,0);
        prompt.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        active=prompt;
        prompt.show();
        name.requestFocus();
        prompt.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String text=SavedPlaylists.trimName(name.getText().toString());
            if(text.isEmpty())name.setError("이름을 입력해 주세요.");
            else if(!SavedPlaylists.validName(text))name.setError("이름에 URL이나 제어 문자를 넣을 수 없습니다.");
            else if(!save(text,true,items))name.setError("같은 이름의 목록이 있습니다.");
            else prompt.dismiss();
        });
    }

    private boolean save(String name,boolean create,LinkedHashMap<String,String> items) {
        int duplicates=SavedPlaylists.add(prefs,name,create,items);
        if(duplicates<0) {
            if(!create)message("재생목록을 다시 선택해 주세요.");
            return false;
        }
        int added=items.size()-duplicates;
        message(name+" · "+added+"개 추가"+(duplicates==0?"":" · 중복 "+duplicates+"개 건너뜀"));
        return true;
    }

    private List<String> entries(SavedPlaylists.Playlist list,Set<String> visible) {
        // Keep missing documents removable. Never show their saved names: an
        // unindexed document could now be in a hidden or inaccessible folder.
        return list.playable(id->visible.contains(id) || !owner.inLibrary(id));
    }

    private void details(SavedPlaylists.Playlist list) {
        Set<String> visible=new HashSet<>(owner.queueCandidates());
        List<String> keys=entries(list,visible);
        String[] labels=new String[keys.size()];
        for(int i=0;i<keys.size();i++) {
            String id=keys.get(i);
            String title=visible.contains(id)?owner.videoTitle(id):"사용할 수 없는 영상";
            labels[i]=(i+1)+".  "+title;
        }
        AlertDialog.Builder builder=dialog(list.name).setNegativeButton("목록",(d,i)->open(java.util.Collections.emptyList()))
                .setNeutralButton("관리",(d,i)->manage(list,keys,labels));
        if(keys.isEmpty())builder.setMessage("저장한 동영상이 없습니다.");
        else builder.setItems(labels,(d,i)->play(keys,i,PlaybackHistory.Start.DEFAULT))
                .setPositiveButton("처음부터 재생",(d,i)->play(keys,0,PlaybackHistory.Start.RESTART));
        active=builder.show();
    }

    private void play(List<String> keys,int index,PlaybackHistory.Start policy) {
        Set<String> visible=new HashSet<>(owner.queueCandidates());
        List<String> order=new ArrayList<>(keys);
        order.removeIf(id->!visible.contains(id));
        if(order.isEmpty()){message("재생할 수 없는 동영상 "+keys.size()+"개입니다.");return;}
        int skipped=keys.size()-order.size();
        if(skipped>0)message("사용할 수 없는 동영상 "+skipped+"개를 건너뜁니다.");
        int position=0;
        for(String id:keys) {
            if(index--<=0)break;
            if(visible.contains(id))position++;
        }
        owner.playSaved(order.get(position%order.size()),order,policy);
    }

    private void manage(SavedPlaylists.Playlist list,List<String> keys,String[] labels) {
        AlertDialog.Builder builder=dialog("목록에서 뺄 동영상 선택").setNegativeButton("취소",null)
                .setNeutralButton("목록 삭제",(d,i)->{
                    active=dialog("재생목록을 삭제할까요?").setMessage(list.name+"\n동영상 원본은 유지됩니다.")
                            .setPositiveButton("삭제",(ignored,which)->SavedPlaylists.remove(prefs,list.name,null))
                            .setNegativeButton("취소",null).show();
                });
        if(!keys.isEmpty())builder.setItems(labels,(d,i)->{
            SavedPlaylists.remove(prefs,list.name,keys.get(i));
            message("재생목록에서 뺐습니다. 원본은 유지됩니다.");
        });
        active=builder.show();
    }
}
