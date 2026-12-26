package kr.lumi.player;

import android.app.Activity;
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
    private JSONArray rows=new JSONArray();

    BasicLibrary(Activity owner, VideoLibrary library, Executor executor,
                 Runnable pick, Runnable grant, java.util.function.Consumer<String> play) {
        super(owner);
        this.library=library;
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
        TextView open=action("파일 열기",pick);
        header.addView(open);
        addView(header,-1,dp(48));
        count=text("동영상 불러오는 중",19,INK,true);
        count.setGravity(Gravity.CENTER_VERTICAL);
        addView(count,-1,dp(66));
        list=new ListView(owner);
        list.setDivider(null);
        list.setAdapter(new Videos());
        list.setOnItemClickListener((parent,view,index,id)->play.accept(rows.optJSONObject(index).optString("id")));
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
        rows=data;
        count.setText(getResources().getString(R.string.video_count,rows.length()));
        boolean denied=mode.equals("denied");
        empty.setText(denied?"동영상을 보려면 접근을 허용해 주세요":mode.equals("error")?
                "동영상을 불러올 수 없습니다":"동영상이 없습니다");
        access.setVisibility(denied||mode.equals("limited")?VISIBLE:GONE);
        access.setText(denied?"동영상 접근 허용":"접근할 동영상 추가");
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
        public int getCount(){return rows.length();}
        public JSONObject getItem(int i){return rows.optJSONObject(i);}
        public long getItemId(int i){return i;}
        public View getView(int i,View view,ViewGroup parent) {
            Row row=view instanceof Row?(Row)view:new Row();
            row.bind(getItem(i));
            return row;
        }
    }
}
