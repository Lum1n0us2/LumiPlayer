package kr.lumi.player;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
import android.icu.text.Collator;
import android.icu.text.RuleBasedCollator;
import java.util.Locale;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.ScrollView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.concurrent.Executor;

/** Native, low-resource UI for missing, outdated or terminated WebView renderers. */
@android.annotation.SuppressLint("ViewConstructor") // Created in code with the active library.
final class BasicLibrary extends LinearLayout {
    private static final int INK=0xff1a1a1a, MUTED=0xff616773, BLUE=0xff0066ff;
    private final TextView count,empty,access,folders,videos;
    private final LinearLayout content,tabs,selection;
    private final ScrollView settings;
    private final FileActions files;
    private JSONArray all=new JSONArray();
    private String directory="",selected;
    private boolean folderMode=true;
    private final ListView list;
    private final VideoLibrary library;
    private final Executor executor;
    private final ArrayList<JSONObject> rows=new ArrayList<>();
    private static final String[] KEYS={"수정일","제목","크기","길이","재생일","재생 상태","해상도","경로","프레임률","파일 형식"};
    private final RuleBasedCollator collator=(RuleBasedCollator)Collator.getInstance(Locale.KOREAN);
    private final SharedPreferences options;
    private final TextView sortButton;
    private final Consumer<Boolean> setRates;
    private boolean ascending;
    private int sort;

    BasicLibrary(Activity owner, VideoLibrary library, Executor executor, FileActions files,
                 Runnable refresh, Runnable pick, Runnable grant, Consumer<String> play,Consumer<Boolean> setRates) {
        super(owner);
        this.library=library;
        this.files=files;
        this.setRates=setRates;
        options=owner.getSharedPreferences("basicLibrary",0);
        sort=options.getInt("sort",0);
        ascending=options.getBoolean("ascending",false);
        collator.setNumericCollation(true);
        collator.setStrength(Collator.SECONDARY);
        this.executor=executor;
        setOrientation(VERTICAL);
        setPadding(dp(18),dp(12),dp(18),0);
        setBackgroundColor(Color.WHITE);
        content=new LinearLayout(owner);
        content.setOrientation(VERTICAL);
        addView(content,-1,-1);
        LinearLayout header=new LinearLayout(owner);
        header.setGravity(Gravity.CENTER_VERTICAL);
        ImageView logo=new ImageView(owner);
        logo.setImageResource(R.drawable.launcher);
        header.addView(logo,dp(38),dp(38));
        header.addView(text("LumiPlayer",21,INK,true),new LayoutParams(0,-2,1));
        header.addView(link("열기",pick),dp(44),dp(48));
        header.addView(link("새로고침",refresh),dp(68),dp(48));
        header.addView(link("설정",()->showSettings(true)),dp(44),dp(48));
        content.addView(header,-1,dp(48));
        count=text("동영상 불러오는 중",19,INK,true);
        count.setGravity(Gravity.CENTER_VERTICAL);
        count.setSingleLine();
        count.setEllipsize(TextUtils.TruncateAt.END);
        count.setOnClickListener(v->{if(!directory.isEmpty())back();});
        LinearLayout tools=new LinearLayout(owner);
        tools.setGravity(Gravity.CENTER_VERTICAL);
        tools.addView(count,new LayoutParams(0,-1,1));
        sortButton=text("",14,BLUE,true);
        sortButton.setGravity(Gravity.CENTER);
        sortButton.setMinWidth(dp(82));
        sortButton.setMinHeight(dp(48));
        sortButton.setOnClickListener(v->chooseSort());
        tools.addView(sortButton);
        content.addView(tools,-1,dp(62));
        list=new ListView(owner);
        list.setDivider(null);
        list.setAdapter(new Videos());
        list.setOnItemClickListener((parent,view,index,id)->{
            JSONObject row=rows.get(index);
            if(selected!=null)select(row);
            else if(row.has("group"))open(true,row.optString("group"));
            else play.accept(row.optString("id"));
        });
        list.setOnItemLongClickListener((parent,view,index,id)->{
            select(rows.get(index));
            return true;
        });
        content.addView(list,new LayoutParams(-1,0,1));
        empty=text("",15,MUTED,false);
        empty.setGravity(Gravity.CENTER);
        content.addView(empty,new LayoutParams(-1,0,1));
        list.setEmptyView(empty);
        access=action("동영상 접근 허용",grant);
        access.setVisibility(GONE);
        LayoutParams p=new LayoutParams(-1,dp(48));
        p.bottomMargin=dp(8);
        content.addView(access,p);
        tabs=new LinearLayout(owner);
        folders=link("폴더",()->open(true,""));
        videos=link("동영상",()->open(false,""));
        tabs.addView(folders,new LayoutParams(0,-1,1));
        tabs.addView(videos,new LayoutParams(0,-1,1));
        content.addView(tabs,-1,dp(58));
        selection=new LinearLayout(owner);
        selection.addView(link("선택 해제",()->select(null)),new LayoutParams(0,-1,1));
        selection.addView(link("이름 변경",()->edit(false)),new LayoutParams(0,-1,1));
        TextView delete=link("삭제",()->edit(true));
        delete.setTextColor(0xffc5303c);
        selection.addView(delete,new LayoutParams(0,-1,1));
        selection.setVisibility(GONE);
        content.addView(selection,-1,dp(58));
        settings=settingsPage();
        settings.setVisibility(GONE);
        addView(settings,-1,-1);
    }

    private TextView link(String label,Runnable clicked) {
        TextView b=text(label,15,BLUE,true);
        b.setGravity(Gravity.CENTER);
        b.setOnClickListener(v->clicked.run());
        return b;
    }

    private void open(boolean groups,String path) {
        folderMode=groups;
        directory=path;
        select(null);
        populate();
        list.setSelection(0);
    }

    boolean back() {
        if(settings.getVisibility()==VISIBLE)showSettings(false);
        else if(selected!=null)select(null);
        else if(!directory.isEmpty())open(true,directory.substring(0,directory.lastIndexOf('/',directory.length()-2)+1));
        else if(!folderMode)open(true,"");
        else return false;
        return true;
    }

    private String key(JSONObject v) {return v.optString("group",v.optString("id"));}
    private void select(JSONObject row) {
        selected=row==null || key(row).equals(selected)?null:key(row);
        tabs.setVisibility(selected==null?VISIBLE:GONE);
        selection.setVisibility(selected==null?GONE:VISIBLE);
        ((BaseAdapter)list.getAdapter()).notifyDataSetChanged();
    }
    private void edit(boolean delete) {
        String id=selected;
        select(null);
        if(id!=null)files.edit(id.endsWith("/"),id,delete);
    }

    private static String path(JSONObject v) {return v.optString("path",v.optString("folder")+"/");}
    private void populate() {
        rows.clear();
        Map<String,JSONObject> groups=new LinkedHashMap<>();
        for(int i=0;i<all.length();i++) {
            JSONObject item=all.optJSONObject(i);
            String path=path(item);
            if(!path.startsWith(directory))continue;
            if(!folderMode || path.equals(directory)) {
                rows.add(item);
                continue;
            }
            int end=path.indexOf('/',directory.length());
            if(end<0)continue;
            String child=path.substring(0,end+1);
            JSONObject g=groups.get(child);
            try {
                if(g==null) {
                    g=new JSONObject().put("group",child).put("path",child)
                            .put("name",path.substring(directory.length(),end))
                            .put("id",item.optString("id")).put("modified",item.optLong("modified"));
                    groups.put(child,g);
                }
                g.put("count",g.optInt("count")+1).put("size",g.optLong("size")+item.optLong("size"))
                        .put("duration",g.optDouble("duration",0)+item.optDouble("duration",0));
            } catch(org.json.JSONException e) {throw new IllegalStateException(e);}
        }
        rows.addAll(groups.values());
        if(rows.isEmpty() && !directory.isEmpty()) {open(true,"");return;}
        if(selected!=null && rows.stream().noneMatch(v->key(v).equals(selected)))select(null);
        folders.setTextColor(folderMode?BLUE:MUTED);
        videos.setTextColor(folderMode?MUTED:BLUE);
        folders.setSelected(folderMode);
        videos.setSelected(!folderMode);
        count.setText(!folderMode?getResources().getString(R.string.video_count,rows.size()):
                directory.isEmpty()?getResources().getString(R.string.folder_count,rows.size()):
                getResources().getString(R.string.folder_back,directory.substring(0,directory.length()-1)));
        sortRows();
    }

    void show(JSONArray data,String mode) {
        all=data;
        populate();
        boolean denied=mode.equals("denied");
        empty.setText(denied?"동영상을 보려면 접근을 허용해 주세요":mode.equals("error")?
                "동영상을 불러올 수 없습니다":"동영상이 없습니다");
        access.setVisibility(denied||mode.equals("limited")?VISIBLE:GONE);
        access.setText(denied?"동영상 접근 허용":"접근할 동영상 추가");
    }

    private void showSettings(boolean on) {
        select(null);
        content.setVisibility(on?GONE:VISIBLE);
        settings.setVisibility(on?VISIBLE:GONE);
        settings.scrollTo(0,0);
    }

    private ScrollView settingsPage() {
        ScrollView page=new ScrollView(getContext());
        LinearLayout body=new LinearLayout(getContext());
        body.setOrientation(VERTICAL);
        page.addView(body);
        TextView back=text("←   설정",21,INK,true);
        back.setGravity(Gravity.CENTER_VERTICAL);
        back.setOnClickListener(v->showSettings(false));
        body.addView(back,-1,dp(56));
        TextView general=text("일반",15,BLUE,true);
        general.setGravity(Gravity.CENTER_VERTICAL);
        body.addView(general,-1,dp(48));
        addSetting(body,"사용 기록 삭제","재생 및 검색 기록을 포함한 사용 기록을 삭제합니다.",()->confirm(true));
        addSetting(body,"설정 초기화","정렬을 기본값으로 되돌립니다.",()->confirm(false));
        addSetting(body,"버전 기록","LumiPlayer 0.0.3 (v3)",null);
        return page;
    }
    private void addSetting(LinearLayout body,String title,String description,Runnable click) {
        LinearLayout row=new LinearLayout(getContext());
        row.setOrientation(VERTICAL);
        row.setPadding(0,dp(16),0,dp(16));
        row.addView(text(title,17,INK,true));
        TextView detail=text(description,14,MUTED,false);
        detail.setPadding(0,dp(4),0,0);
        row.addView(detail);
        if(click!=null)row.setOnClickListener(v->click.run());
        body.addView(row,-1,-2);
    }
    private void confirm(boolean clear) {
        new AlertDialog.Builder(getContext()).setTitle(clear?"사용 기록을 삭제할까요?":"설정을 초기화할까요?")
                .setMessage(clear?"재생 및 검색 기록을 삭제합니다. 동영상과 즐겨찾기는 유지됩니다.":
                        "설정을 기본값으로 되돌립니다. 사용 기록과 즐겨찾기는 유지됩니다.")
                .setNegativeButton("취소",null).setPositiveButton(clear?"기록 삭제":"초기화",(d,i)->{
                    updateOptions(options,clear);
                    // Apply the change to the bundled UI if the device upgrades WebView later.
                    options.edit().putInt("webChanges",options.getInt("webChanges",0)|(clear?1:2)).apply();
                    if(clear)sortRows();else applySort(0,false);
                    Toast.makeText(getContext(),clear?"사용 기록을 삭제했습니다":"설정을 초기화했습니다",Toast.LENGTH_SHORT).show();
                }).show();
    }
    static void updateOptions(SharedPreferences options,boolean clear) {
        SharedPreferences.Editor edit=options.edit();
        if(clear) {
            for(String key:options.getAll().keySet())
                if(key.startsWith("seen:") || key.startsWith("status:"))edit.remove(key);
        } else edit.remove("sort").remove("ascending");
        edit.apply();
    }
    void discardDeleted(String key) {
        SharedPreferences.Editor edit=options.edit();
        for(int i=0;i<all.length();i++) {
            JSONObject item=all.optJSONObject(i);
            String id=item.optString("id");
            if(id.equals(key) || (key.endsWith("/") && path(item).startsWith(key)))
                edit.remove("seen:"+id).remove("status:"+id);
        }
        edit.apply();
    }

    boolean needsRates() {return sort==8;}
    void markPlayed(String id,boolean complete) {
        options.edit().putLong("seen:"+id,System.currentTimeMillis())
                .putInt("status:"+id,complete?3:2).apply();
        if(sort==4 || sort==5)sortRows();
    }

    private void chooseSort() {
        int[] selected={sort};
        new AlertDialog.Builder(getContext()).setTitle("정렬 기준")
            .setSingleChoiceItems(KEYS,sort,(dialog,i)->selected[0]=i)
            .setNeutralButton("취소",null)
            .setNegativeButton("오름차순 ↑",(dialog,i)->applySort(selected[0],true))
            .setPositiveButton("내림차순 ↓",(dialog,i)->applySort(selected[0],false)).show();
    }

    private void applySort(int key,boolean asc) {
        boolean wasRates=needsRates();
        sort=key;
        ascending=asc;
        options.edit().putInt("sort",sort).putBoolean("ascending",ascending).apply();
        sortRows();
        list.setSelection(0);
        if(wasRates!=needsRates())setRates.accept(needsRates());
    }

    private String label(JSONObject v) {
        String name=v.optString("name");
        if(sort==7)return v.optString("path",v.optString("folder")+"/");
        if(sort==9)return name.contains(".")?name.substring(name.lastIndexOf('.')+1):v.optString("mime");
        return name;
    }

    private double value(JSONObject v) {
        switch(sort) {
            case 2:return v.optLong("size");
            case 3:return v.optDouble("duration",0);
            case 4:return options.getLong("seen:"+v.optString("id"),0);
            case 5:return options.getInt("status:"+v.optString("id"),1);
            case 6:return (long)v.optInt("width")*v.optInt("height");
            case 8:return v.optInt("fps");
            default:return v.optLong("modified");
        }
    }

    private void sortRows() {
        sortButton.setText(getResources().getString(R.string.order_label,KEYS[sort],ascending?"↑":"↓"));
        Comparator<JSONObject> order=(a,b)->{
            if(a.has("group")!=b.has("group"))return a.has("group")?-1:1;
            int cmp;
            if(sort==1 || sort==7 || sort==9)cmp=collator.compare(label(a),label(b));
            else {
                double x=value(a),y=value(b);
                if((x==0)!=(y==0))return x==0?1:-1;
                cmp=Double.compare(x,y);
            }
            if(cmp==0)return collator.compare(a.optString("name"),b.optString("name"));
            return ascending?cmp:-cmp;
        };
        rows.sort(order);
        ((BaseAdapter)list.getAdapter()).notifyDataSetChanged();
    }

    private int dp(int n) { return Math.round(getResources().getDisplayMetrics().density*n); }
    private TextView text(String value,int size,int color,boolean bold) {
        TextView t=new TextView(getContext());
        t.setText(value);t.setTextSize(size);t.setTextColor(color);
        if(bold)t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }
    private TextView action(String name,Runnable onClick) {
        TextView t=text(name,14,Color.WHITE,true);
        GradientDrawable bg=new GradientDrawable();
        bg.setCornerRadius(dp(6));bg.setColor(BLUE);
        t.setBackground(bg);t.setGravity(Gravity.CENTER);
        t.setMinHeight(dp(42));t.setPadding(dp(14),0,dp(14),0);
        t.setOnClickListener(v->onClick.run());
        return t;
    }
    private final class Row extends LinearLayout {
        final ImageView thumb;
        final TextView name,detail;
        Row() {
            super(BasicLibrary.this.getContext());
            setPadding(0,dp(9),0,dp(9));
            setGravity(Gravity.CENTER_VERTICAL);
            thumb=new ImageView(getContext());
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            GradientDrawable bg=new GradientDrawable();
            bg.setCornerRadius(dp(6));bg.setColor(0xffeef3fa);
            thumb.setBackground(bg);thumb.setClipToOutline(true);
            addView(thumb,dp(112),dp(64));
            LinearLayout info=new LinearLayout(getContext());
            info.setOrientation(VERTICAL);
            info.setPadding(dp(14),0,0,0);
            name=text("",16,INK,true);
            detail=text("",13,MUTED,false);
            for(TextView label:new TextView[]{name,detail}) {
                label.setSingleLine();label.setEllipsize(TextUtils.TruncateAt.END);
                info.addView(label);
            }
            addView(info,new LayoutParams(0,-2,1));
        }
        void bind(JSONObject item) {
            String id=item.optString("id");
            boolean active=key(item).equals(selected);
            setBackgroundColor(active?0xffedf4ff:Color.WHITE);
            name.setTextColor(active?BLUE:INK);
            name.setText(item.optString("name"));
            int seconds=item.optInt("duration");
            String folder=item.optString("folder");
            if(item.has("group"))detail.setText(getResources().getString(R.string.folder_videos,item.optInt("count")));
            else detail.setText(seconds>0?getResources().getString(R.string.folder_duration,
                    folder,seconds/60,seconds%60):folder);
            if(id.equals(thumb.getTag()))return;
            thumb.setTag(id);
            thumb.setImageResource(R.drawable.launcher);
            executor.execute(()->{
                byte[] bytes=library.thumbnail(id,false);
                if(bytes==null)return;
                Bitmap image=BitmapFactory.decodeByteArray(bytes,0,bytes.length);
                thumb.post(()->{if(id.equals(thumb.getTag()))thumb.setImageBitmap(image);});
            });
        }
    }
    private final class Videos extends BaseAdapter {
        public int getCount(){return rows.size();}
        public JSONObject getItem(int i){return rows.get(i);}
        public long getItemId(int i){return i;}
        public View getView(int i,View view,ViewGroup parent) {
            Row row=view instanceof Row?(Row)view:new Row();
            row.bind(getItem(i));
            return row;
        }
    }
}
