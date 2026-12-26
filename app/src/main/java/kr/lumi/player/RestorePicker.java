package kr.lumi.player;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.format.DateUtils;
import android.text.format.Formatter;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.SearchView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Consumer;

import kr.lumi.player.BackupLinks.Candidate;
import kr.lumi.player.BackupLinks.Source;

/** Only the restore preview can commit. Closing this picker never writes records. */
final class RestorePicker {
    private final Activity owner;
    private final int gap;
    private AlertDialog dialog;

    RestorePicker(Activity owner) {
        this.owner=owner;
        gap=Math.round(8*owner.getResources().getDisplayMetrics().density);
    }

    void dismiss() {
        if(dialog!=null)dialog.dismiss();
        dialog=null;
    }

    private void show(AlertDialog.Builder builder) {
        dismiss();
        dialog=builder.create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.setOnDismissListener(d->{if(dialog==d)dialog=null;});
        dialog.show();
    }

    private String metadata(long duration,long size) {
        String time=duration>0?DateUtils.formatElapsedTime(duration/1000):"";
        if(size<=0)return time;
        return time+(time.isEmpty()?"":"  ·  ")+Formatter.formatFileSize(owner,size);
    }

    private String describe(Source video) {
        List<String> details=new ArrayList<>();
        String info=metadata(video.duration,video.size);
        if(!info.isEmpty())details.add(info);
        if(!video.playlist.isEmpty())details.add(video.playlist);
        if(video.favorite)details.add("즐겨찾기");
        if(video.marks>0)details.add("북마크 "+video.marks+"개"+(video.mark.isEmpty()?"":" ("+video.mark+")"));
        if(video.position>=0)details.add("재생 기록 "+DateUtils.formatElapsedTime(video.position/1000));
        return String.join("  ·  ",details);
    }

    private abstract class Rows<T> extends BaseAdapter {
        final List<T> items=new ArrayList<>();
        @Override public int getCount() {return items.size();}
        @Override public T getItem(int i) {return items.get(i);}
        @Override public long getItemId(int i) {return i;}
        abstract String title(T item);
        abstract String detail(T item);
        @Override public View getView(int index,View recycled,ViewGroup parent) {
            LinearLayout cell=(LinearLayout)recycled;
            if(cell==null) {
                cell=new LinearLayout(parent.getContext());
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setPadding(3*gap,2*gap,3*gap,2*gap);
                TextView title=new TextView(cell.getContext());
                title.setTextAppearance(android.R.style.TextAppearance_Material_Subhead);
                cell.addView(title);
                TextView detail=new TextView(cell.getContext());
                detail.setTextAppearance(android.R.style.TextAppearance_Material_Caption);
                detail.setPadding(0,gap/2,0,0);
                cell.addView(detail);
            }
            T item=getItem(index);
            ((TextView)cell.getChildAt(0)).setText(title(item));
            ((TextView)cell.getChildAt(1)).setText(detail(item));
            return cell;
        }
    }

    void sources(Collection<Source> sources,Consumer<Source> select,Runnable back) {
        Rows<Source> rows=new Rows<>() {
            String title(Source item) {
                return "백업 영상 "+item.number+(item.selected.isEmpty()?"":"  →  "+item.selected);
            }
            String detail(Source item) {return describe(item);}
        };
        rows.items.addAll(sources);
        show(new AlertDialog.Builder(owner).setTitle("연결할 백업 영상 선택")
                .setAdapter(rows,(d,i)->select.accept(rows.getItem(i)))
                .setNegativeButton("미리보기",(d,i)->back.run()).setOnCancelListener(d->back.run()));
    }

    private String location(Candidate item) {
        String info=metadata(item.duration,item.size);
        return item.path+(info.isEmpty()?"":"\n"+info);
    }

    void candidates(Source source,List<Candidate> choices,Consumer<String> apply,Runnable back) {
        Rows<Candidate> rows=new Rows<>() {
            String title(Candidate item) {return (item.suggested()?"추천  ·  ":"")+item.name;}
            String detail(Candidate item) {return location(item);}
        };
        rows.items.addAll(choices);
        String summary=metadata(source.duration,source.size);
        AlertDialog.Builder builder=new AlertDialog.Builder(owner).setTitle("백업 영상 "+source.number+
                        (summary.isEmpty()?" 연결":"  ·  "+summary))
                .setNegativeButton("이전",(d,i)->back.run()).setOnCancelListener(d->back.run());
        if(!source.selected.isEmpty())builder.setNeutralButton("연결 해제",(d,i)->apply.accept(null));
        LinearLayout panel=new LinearLayout(builder.getContext());
        panel.setOrientation(LinearLayout.VERTICAL);
        TextView hint=new TextView(panel.getContext());
        hint.setPadding(3*gap,gap,3*gap,gap);
        hint.setText(source.nameHash==null?"이전 백업에는 추천 정보가 없습니다. 영상을 직접 선택하세요."
                :"이름이나 크기가 일치하면 추천합니다. 폴더와 길이도 확인하세요.");
        panel.addView(hint);
        SearchView search=new SearchView(panel.getContext());
        search.setIconifiedByDefault(false);
        search.setQueryHint("파일명 또는 폴더 검색");
        search.setPadding(gap,0,gap,0);
        panel.addView(search);
        TextView empty=new TextView(panel.getContext());
        empty.setText("연결할 수 있는 영상이 없습니다.");
        empty.setPadding(3*gap,2*gap,3*gap,2*gap);
        panel.addView(empty);
        ListView list=new ListView(panel.getContext());
        list.setEmptyView(empty);
        list.setAdapter(rows);
        panel.addView(list,new LinearLayout.LayoutParams(-1,0,1));
        search.setOnQueryTextListener(new SearchView.OnQueryTextListener() {
            public boolean onQueryTextSubmit(String text) {search.clearFocus();return true;}
            public boolean onQueryTextChange(String text) {
                String filter=LibrarySelection.normalized(text.trim());
                rows.items.clear();
                for(Candidate item:choices)if(item.search.contains(filter))rows.items.add(item);
                rows.notifyDataSetChanged();
                list.setSelection(0);
                return true;
            }
        });
        list.setOnItemClickListener((parent,view,i,id)->{
            Candidate item=rows.getItem(i);
            Runnable again=()->candidates(source,choices,apply,back);
            show(new AlertDialog.Builder(owner).setTitle("이 영상에 연결할까요?")
                    .setMessage("백업 영상 "+source.number+"\n"+describe(source)+"\n\n"+item.name+"\n"+location(item)
                            +"\n\n미리보기에서 복원을 눌러야 저장됩니다.")
                    .setNegativeButton("다시 선택",(d,which)->again.run()).setOnCancelListener(d->again.run())
                    .setPositiveButton("연결",(d,which)->apply.accept(item.ref)));
        });
        show(builder.setView(panel));
        search.clearFocus();
    }
}
