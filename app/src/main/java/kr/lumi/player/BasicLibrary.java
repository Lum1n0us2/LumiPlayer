package kr.lumi.player;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.Comparator;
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

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.concurrent.Executor;

/** Native, low-resource UI for missing, outdated or terminated WebView renderers. */
@android.annotation.SuppressLint("ViewConstructor") // Created in code with the active library.
final class BasicLibrary extends LinearLayout {
    private static final int INK=0xff1a1a1a, MUTED=0xff616773, BLUE=0xff0066ff;
    private final TextView count,empty,access;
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

    BasicLibrary(Activity owner, VideoLibrary library, Executor executor,
                 Runnable refresh, Runnable pick, Runnable grant, Consumer<String> play,Consumer<Boolean> setRates) {
        super(owner);
        this.library=library;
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
        LinearLayout header=new LinearLayout(owner);
        header.setGravity(Gravity.CENTER_VERTICAL);
        ImageView logo=new ImageView(owner);
        logo.setImageResource(R.drawable.launcher);
        header.addView(logo,dp(38),dp(38));
        header.addView(text("LumiPlayer",21,INK,true),new LayoutParams(0,-2,1));
        TextView open=text("열기",14,MUTED,true);
        open.setGravity(Gravity.CENTER);
        open.setContentDescription("동영상 파일 직접 열기");
        open.setOnClickListener(v->pick.run());
        header.addView(open,dp(50),dp(48));
        header.addView(action("새로고침",refresh));
        addView(header,-1,dp(48));
        count=text("동영상 불러오는 중",19,INK,true);
        count.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout tools=new LinearLayout(owner);
        tools.setGravity(Gravity.CENTER_VERTICAL);
        tools.addView(count,new LayoutParams(0,-1,1));
        sortButton=text("",14,BLUE,true);
        sortButton.setGravity(Gravity.CENTER);
        sortButton.setMinWidth(dp(82));
        sortButton.setMinHeight(dp(48));
        sortButton.setOnClickListener(v->chooseSort());
        tools.addView(sortButton);
        addView(tools,-1,dp(66));
        list=new ListView(owner);
        list.setDivider(null);
        list.setAdapter(new Videos());
        list.setOnItemClickListener((parent,view,index,id)->play.accept(rows.get(index).optString("id")));
        addView(list,new LayoutParams(-1,0,1));
        empty=text("",15,MUTED,false);
        empty.setGravity(Gravity.CENTER);
        addView(empty,new LayoutParams(-1,0,1));
        list.setEmptyView(empty);
        access=action("동영상 접근 허용",grant);
        access.setVisibility(GONE);
        LayoutParams p=new LayoutParams(-1,dp(48));
        p.bottomMargin=dp(24);
        addView(access,p);
    }

    void show(JSONArray data,String mode) {
        rows.clear();
        for(int i=0;i<data.length();i++)rows.add(data.optJSONObject(i));
        count.setText(getResources().getString(R.string.video_count,rows.size()));
        boolean denied=mode.equals("denied");
        empty.setText(denied?"동영상을 보려면 접근을 허용해 주세요":mode.equals("error")?
                "동영상을 불러올 수 없습니다":"동영상이 없습니다");
        access.setVisibility(denied||mode.equals("limited")?VISIBLE:GONE);
        access.setText(denied?"동영상 접근 허용":"접근할 동영상 추가");
        sortRows();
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
            name.setText(item.optString("name"));
            int seconds=item.optInt("duration");
            String folder=item.optString("folder");
            detail.setText(seconds>0?getResources().getString(R.string.folder_duration,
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
