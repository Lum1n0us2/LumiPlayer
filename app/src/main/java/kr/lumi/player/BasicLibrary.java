package kr.lumi.player;

import android.widget.CheckBox;
import android.widget.EditText;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.inputmethod.InputMethodManager;
import java.util.HashMap;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.BiConsumer;
import java.util.function.IntConsumer;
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

import static kr.lumi.player.LibrarySelection.key;

/** Native, low-resource UI for missing, outdated or terminated WebView renderers. */
@android.annotation.SuppressLint("ViewConstructor") // Created in code with the active library.
final class BasicLibrary extends LinearLayout {
    private int ink=0xff1a1a1a,muted=0xff616773,accent=0xff0066ff;
    private static final String[] THEMES={"시스템 설정","라이트","다크","OLED 블랙"};
    private static final int ROOT=0,GENERAL=1,CATALOG=2,CONTROLS=3;
    private static final String[] PAGES={"설정","일반","목록","재생 및 제스처"};
    private final MainActivity owner;
    private final Runnable refresh;
    private final LinearLayout settingsBody;
    private boolean dark;
    private int page;
    private final TextView count,empty,access,folders,videos,summary;
    private final LinearLayout content,header,selectionHeader,tabs,selection;
    private final ScrollView settings;
    private final FileActions files;
    private JSONArray all=new JSONArray();
    private String directory="";
    private final Set<String> selected=new LinkedHashSet<>();
    private final Set<String> pinned=new LinkedHashSet<>(),excluded=new LinkedHashSet<>();
    private final Map<String,List<JSONObject>> members=new HashMap<>();
    private LibrarySelection batch;
    private boolean folderMode=true;
    private final ListView list;
    private final VideoLibrary library;
    private final Executor executor;
    private final ArrayList<JSONObject> rows=new ArrayList<>();
    private final Map<String,FolderAnchor> parentAnchors=new HashMap<>();
    private static final String[] KEYS={"수정일","제목","크기","길이","재생일","재생 상태","해상도","경로","프레임률","파일 형식"};
    private final RuleBasedCollator collator=(RuleBasedCollator)Collator.getInstance(Locale.KOREAN);
    private final SharedPreferences options;
    private final TextView sortButton,searchButton;
    private final EditText search;
    private TextView cacheLabel;
    private final Map<String,String> names=new HashMap<>();
    private final Runnable filterRows=()->{populate();listToTop();};
    private final BiConsumer<Boolean,String> setRates;
    private boolean ascending;
    private int sort;

    BasicLibrary(MainActivity owner, VideoLibrary library, Executor executor, FileActions files,
                 Runnable refresh, Runnable pick, Runnable grant, Consumer<String> play,BiConsumer<Boolean,String> setRates) {
        super(owner);
        this.owner=owner;
        this.refresh=refresh;
        this.library=library;
        this.files=files;
        this.setRates=setRates;
        options=Records.open(owner);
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
        header=new LinearLayout(owner);
        header.setGravity(Gravity.CENTER_VERTICAL);
        ImageView logo=new ImageView(owner);
        logo.setImageResource(R.drawable.launcher);
        header.addView(logo,dp(38),dp(38));
        header.addView(text("LumiPlayer",21,ink,true),new LayoutParams(0,-2,1));
        header.addView(link("열기",pick),dp(48),dp(48));
        header.addView(link("새로고침",refresh),dp(68),dp(48));
        header.addView(link("설정",()->showSettings(true)),dp(48),dp(48));
        content.addView(header,-1,dp(48));
        selectionHeader=new LinearLayout(owner);
        selectionHeader.setGravity(Gravity.CENTER_VERTICAL);
        summary=text("",14,ink,true);
        summary.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        selectionHeader.addView(summary,new LayoutParams(0,-2,1));
        selectionHeader.addView(link("전체 선택",this::selectAll),dp(76),dp(48));
        selectionHeader.addView(link("선택 해제",this::clearSelection),dp(76),dp(48));
        selectionHeader.setVisibility(GONE);
        content.addView(selectionHeader,-1,-2);
        count=text("동영상 불러오는 중",19,ink,true);
        count.setGravity(Gravity.CENTER_VERTICAL);
        count.setSingleLine();
        count.setEllipsize(TextUtils.TruncateAt.END);
        count.setOnClickListener(v->{if(!directory.isEmpty())back();});
        LinearLayout tools=new LinearLayout(owner);
        tools.setGravity(Gravity.CENTER_VERTICAL);
        tools.addView(count,new LayoutParams(0,-1,1));
        sortButton=text("",14,accent,true);
        sortButton.setGravity(Gravity.CENTER);
        sortButton.setMinWidth(dp(82));
        sortButton.setMinHeight(dp(48));
        sortButton.setOnClickListener(v->chooseSort());
        searchButton=link("검색",()->toggleSearch());
        tools.addView(searchButton,dp(48),dp(48));
        tools.addView(sortButton);
        content.addView(tools,-1,dp(62));
        search=new EditText(owner);
        search.setHint("파일명 또는 폴더명 검색");
        search.setSingleLine();
        search.setSaveEnabled(false);
        search.setImportantForAutofill(IMPORTANT_FOR_AUTOFILL_NO);
        search.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        search.setVisibility(GONE);
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s,int start,int count,int after) {}
            public void onTextChanged(CharSequence s,int start,int before,int count) {}
            public void afterTextChanged(Editable text) {
                removeCallbacks(filterRows);
                if(search.getVisibility()==VISIBLE) {
                    clearSelection();
                    postDelayed(filterRows,all.length()>300?110:0);
                }
            }
        });
        content.addView(search,-1,dp(48));
        list=new ListView(owner);
        list.setDivider(null);
        list.setAdapter(new Videos());
        list.setOnItemClickListener((parent,view,index,id)->{
            JSONObject row=rows.get(index);
            if(!selected.isEmpty())select(row);
            else if(row.has("group"))open(true,row.optString("group"));
            else play.accept(row.optString("id"));
        });
        list.setOnItemLongClickListener((parent,view,index,id)->{
            InputMethodManager keyboard=owner.getSystemService(InputMethodManager.class);
            if(keyboard!=null)keyboard.hideSoftInputFromWindow(search.getWindowToken(),0);
            select(rows.get(index));
            return true;
        });
        content.addView(list,new LayoutParams(-1,0,1));
        empty=text("",15,muted,false);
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
        tabs.addView(link("재생목록",()->owner.playlists(Collections.emptyList())),new LayoutParams(0,-1,1));
        content.addView(tabs,-1,dp(58));
        selection=new LinearLayout(owner);
        selection.addView(link("이동",()->runBatch("move")),new LayoutParams(0,-1,1));
        selection.addView(link("복사",()->runBatch("copy")),new LayoutParams(0,-1,1));
        selection.addView(link("공유",()->runBatch("share")),new LayoutParams(0,-1,1));
        TextView delete=link("삭제",()->runBatch("delete"));
        delete.setTextColor(0xffc5303c);
        selection.addView(delete,new LayoutParams(0,-1,1));
        selection.addView(link("더보기",this::moreActions),new LayoutParams(0,-1,1));
        selection.setVisibility(GONE);
        content.addView(selection,-1,dp(58));
        settings=new ScrollView(owner);
        settingsBody=new LinearLayout(owner);
        settingsBody.setOrientation(VERTICAL);
        settings.addView(settingsBody);
        settings.setVisibility(GONE);
        addView(settings,-1,-1);
        applyTheme();
    }

    private TextView link(String label,Runnable clicked) {
        TextView b=text(label,15,accent,true);
        b.setGravity(Gravity.CENTER);
        b.setOnClickListener(v->clicked.run());
        return b;
    }

    private void listToTop() {list.setSelection(0);}

    private void toggleSearch() {
        clearSelection();
        boolean opening=search.getVisibility()!=VISIBLE;
        searchButton.setText(opening?"닫기":"검색");
        search.setVisibility(opening?VISIBLE:GONE);
        removeCallbacks(filterRows);
        InputMethodManager keyboard=owner.getSystemService(InputMethodManager.class);
        if(opening) {
            search.requestFocus();
            if(keyboard!=null)keyboard.showSoftInput(search,InputMethodManager.SHOW_IMPLICIT);
        } else {
            if(keyboard!=null)keyboard.hideSoftInputFromWindow(search.getWindowToken(),0);
            search.setText("");
            populate();
        }
    }
    private FolderAnchor anchor() {
        int first=list.getFirstVisiblePosition();
        View row=list.getChildAt(0);
        if(row==null || first<0 || first>=rows.size())return null;
        return new FolderAnchor(rows,LibrarySelection::key,first,row.getTop()-list.getListPaddingTop());
    }
    private void restore(FolderAnchor anchor) {
        int index=anchor.locate(rows,LibrarySelection::key);
        if(index>=0)list.setSelectionFromTop(index,anchor.top);
    }
    private void refreshRows() {
        FolderAnchor current=anchor();
        String path=directory;
        populate();
        if(current!=null && path.equals(directory))restore(current);
    }
    private String parent() {
        return directory.substring(0,directory.lastIndexOf('/',directory.length()-2)+1);
    }
    private void open(boolean groups,String path) {
        if(search.getVisibility()==VISIBLE)toggleSearch();
        if(groups && folderMode && path.startsWith(directory) && !path.equals(directory)) {
            FolderAnchor current=anchor();
            if(current!=null)parentAnchors.put(directory,current);
        }
        FolderAnchor saved=groups?parentAnchors.remove(path):null;
        parentAnchors.keySet().removeIf(p->!groups || !path.startsWith(p));
        boolean wasRates=needsRates();
        folderMode=groups;
        directory=path;
        int local=path.isEmpty()?0:options.getInt("folderSort:"+path,0);
        sort=local==0?options.getInt("sort",0):Math.abs(local)-1;
        ascending=local==0?options.getBoolean("ascending",false):local>0;
        if(wasRates || needsRates())setRates.accept(needsRates(),directory);
        clearSelection();
        populate();
        if(path.equals(directory)) {
            if(saved!=null)restore(saved);
            else listToTop();
        }
    }

    boolean back() {
        if(settings.getVisibility()==VISIBLE) {
            if(page!=ROOT)settingsPage(ROOT);else showSettings(false);
        }
        else if(!selected.isEmpty())clearSelection();
        else if(search.getVisibility()==VISIBLE)toggleSearch();
        else if(!directory.isEmpty())open(true,parent());
        else if(!folderMode)open(true,"");
        else return false;
        return true;
    }

    private void select(JSONObject row) {
        String id=key(row);
        if(!selected.add(id))selected.remove(id);
        updateSelection();
    }
    private void selectAll() {
        for(JSONObject row:rows)selected.add(key(row));
        updateSelection();
    }
    private void clearSelection() {
        if(selected.isEmpty())return;
        selected.clear();
        updateSelection();
    }
    private void updateSelection() {
        batch=selected.isEmpty()?null:new LibrarySelection(rows,selected,members);
        if(batch!=null)selected.retainAll(batch.keys);
        boolean active=!selected.isEmpty();
        header.setVisibility(active?GONE:VISIBLE);
        selectionHeader.setVisibility(active?VISIBLE:GONE);
        tabs.setVisibility(active?GONE:VISIBLE);
        selection.setVisibility(active?VISIBLE:GONE);
        if(active) {
            String size=android.text.format.Formatter.formatFileSize(owner,batch.bytes);
            if(batch.unknownSize)size=batch.bytes>0?size+" + 일부 미상":"용량 미상";
            String label="동영상 "+batch.ids.size()+"개 · "+size;
            summary.setText(label);
        }
        ((BaseAdapter)list.getAdapter()).notifyDataSetChanged();
    }
    private void runBatch(String action) {
        if(batch==null || batch.ids.isEmpty())return;
        ArrayList<String> ids=new ArrayList<>(batch.ids);
        boolean hasFolder=!batch.folders.isEmpty();
        clearSelection();
        files.batch(action,ids,hasFolder);
    }
    private void moreActions() {
        LibrarySelection chosen=batch;
        if(chosen==null)return;
        Map<String,Runnable> actions=new LinkedHashMap<>();
        if(chosen.folders.isEmpty() && chosen.ids.size()==1)actions.put("기록 없이 재생",()->{
            String id=chosen.ids.iterator().next();
            clearSelection();
            if(search.getVisibility()==VISIBLE)toggleSearch();
            owner.requestPrivate(id);
        });
        actions.put("재생목록에 추가",()->{
            clearSelection();
            owner.playlists(new ArrayList<>(chosen.ids));
        });
        if(chosen.keys.size()==1)actions.put("이름 변경",()->{
            clearSelection();
            files.edit(chosen.foldersOnly(),chosen.keys.iterator().next(),false);
        });
        if(chosen.foldersOnly()) {
            boolean unpin=pinned.containsAll(chosen.folders);
            actions.put(unpin?"고정 해제":"상단 고정",()->{
                if(unpin)pinned.removeAll(chosen.folders);
                else pinned.addAll(chosen.folders);
                saveFolders();
                if(!unpin)listToTop();
            });
            actions.put("목록에서 제외",()->{
                excluded.addAll(chosen.folders);
                saveFolders();
                Toast.makeText(owner,"설정 → 목록에서 제외한 폴더를 복원할 수 있습니다.",Toast.LENGTH_SHORT).show();
            });
        }
        if(chosen.removable())actions.put("목록에서 제거",()->runBatch("remove"));
        String[] labels=actions.keySet().toArray(new String[0]);
        dialog().setTitle(summary.getText()).setItems(labels,(d,i)->{
            // A rescan while this dialog is open may have changed its targets.
            if(batch!=null && batch.keys.equals(chosen.keys) && batch.ids.equals(chosen.ids)
                    && batch.removable()==chosen.removable())actions.get(labels[i]).run();
            else Toast.makeText(owner,"목록이 변경되었습니다. 다시 선택해 주세요.",Toast.LENGTH_SHORT).show();
        }).setNegativeButton("취소",null).show();
    }
    private static void readPaths(JSONArray paths,Set<String> target) {
        target.clear();
        if(paths==null)return;
        for(int i=0;i<paths.length();i++) {
            String path=paths.optString(i);
            if(path.endsWith("/"))target.add(path);
        }
    }
    private void saveFolders() {
        JSONObject data=owner.folderOptions();
        try {
            data.put("pinned",new JSONArray(pinned));
            data.put("excluded",new JSONArray(excluded));
        } catch(org.json.JSONException e) {throw new IllegalStateException(e);}
        owner.setFolderOptions(data);
        clearSelection();
        refreshRows();
    }
    private void restoreFolders() {
        String[] paths=excluded.toArray(new String[0]);
        Set<String> restore=new LinkedHashSet<>();
        dialog().setTitle("복원할 폴더 선택").setMultiChoiceItems(paths,null,(d,i,checked)->{
            if(checked)restore.add(paths[i]);
            else restore.remove(paths[i]);
        }).setNegativeButton("취소",null).setPositiveButton("복원",(d,i)->{
            if(!excluded.removeAll(restore))return;
            saveFolders();
            settingsPage(CATALOG);
        }).show();
    }
    private void readFolders() {
        JSONObject data=owner.folderOptions();
        readPaths(data.optJSONArray("pinned"),pinned);
        readPaths(data.optJSONArray("excluded"),excluded);
    }

    private static String path(JSONObject v) {return v.optString("path",v.optString("folder")+"/");}
    private void populate() {
        rows.clear();
        members.clear();
        readFolders();
        String query=LibrarySelection.normalized(search.getText().toString().trim());
        Map<String,JSONObject> groups=new LinkedHashMap<>();
        for(int i=0;i<all.length();i++) {
            JSONObject item=all.optJSONObject(i);
            String path=path(item);
            if(!LibrarySelection.inScope(path,directory,excluded))continue;
            if(!LibrarySelection.matches(item.optString("name"),path,query,names))continue;
            if(!query.isEmpty() || !folderMode || path.equals(directory)) {
                rows.add(item);
                continue;
            }
            int end=path.indexOf('/',directory.length());
            if(end<0)continue;
            String child=path.substring(0,end+1);
            members.computeIfAbsent(child,k->new ArrayList<>()).add(item);
            JSONObject g=groups.get(child);
            try {
                if(g==null) {
                    g=new JSONObject().put("group",child).put("path",child)
                            .put("name",path.substring(directory.length(),end))
                            .put("id",item.optString("id")).put("representative",item);
                    groups.put(child,g);
                } else if(preferForFolder(item,g.getJSONObject("representative"))) {
                    g.put("representative",item).put("id",item.optString("id"));
                }
                g.put("modified",Math.max(g.optLong("modified"),item.optLong("modified")));
                g.put("count",g.optInt("count")+1).put("size",g.optLong("size")+item.optLong("size"))
                        .put("duration",g.optDouble("duration",0)+item.optDouble("duration",0));
            } catch(org.json.JSONException e) {throw new IllegalStateException(e);}
        }
        rows.addAll(groups.values());
        if(query.isEmpty() && rows.isEmpty() && !directory.isEmpty()) {open(true,parent());return;}
        folders.setTextColor(folderMode?accent:muted);
        videos.setTextColor(folderMode?muted:accent);
        folders.setSelected(folderMode);
        videos.setSelected(!folderMode);
        count.setText(!query.isEmpty()?"검색 결과  "+rows.size():!folderMode?getResources().getString(R.string.video_count,rows.size()):
                directory.isEmpty()?getResources().getString(R.string.folder_count,rows.size()):
                getResources().getString(R.string.folder_back,directory.substring(0,directory.length()-1)));
        sortRows();
    }

    void show(JSONArray data,String mode) {
        names.clear();
        all=data;
        refreshRows();
        boolean denied=mode.equals("denied");
        empty.setText(denied?"동영상을 보려면 접근을 허용해 주세요":mode.equals("error")?
                "동영상을 불러올 수 없습니다":"동영상이 없습니다");
        access.setVisibility(denied||mode.equals("limited")?VISIBLE:GONE);
        access.setText(denied?"동영상 접근 허용":"접근할 동영상 추가");
    }

    private void showSettings(boolean on) {
        clearSelection();
        content.setVisibility(on?GONE:VISIBLE);
        settings.setVisibility(on?VISIBLE:GONE);
        if(on)settingsPage(ROOT);
    }

    void trialChanged() {applyTheme();}
    void leaveTrialSettings() {showSettings(false);}

    private void settingsPage(int level) {
        page=level;
        cacheLabel=null;
        settings.scrollTo(0,0);
        LinearLayout body=settingsBody;
        body.removeAllViews();
        TextView title=text("←   "+PAGES[level],20,ink,true);
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setOnClickListener(v->back());
        body.addView(title,-1,dp(52));
        if(level==ROOT) {
            addSetting(PAGES[GENERAL],null,"›",()->settingsPage(GENERAL));
            addSetting(PAGES[CATALOG],null,"›",()->settingsPage(CATALOG));
            addSetting(PAGES[CONTROLS],null,"›",()->settingsPage(CONTROLS));
            addSetting("개인정보 보호와 백업","앱 잠금과 기록 보관 기간을 관리합니다.","›",owner::basicPrivacy);
            addSetting("새 화면 체험","설정과 동영상 목록을 새 화면에서 열어 봅니다.","›",()->TrialScreens.open(owner));
        } else if(level==GENERAL) {
            addSetting("테마",null,THEMES[options.getInt("theme",0)]+"  ›",this::chooseTheme);
            int delay=hideDelay(options);
            addSetting("조작 버튼 자동 숨김",null,delayLabel(delay)+"  ›",this::chooseDelay);
            LinearLayout clearCache=addSetting("썸네일 캐시","사용량 확인 중","비우기",()->
                    dialog().setTitle("썸네일 캐시를 비울까요?")
                            .setMessage("동영상과 재생 기록은 유지됩니다. 썸네일은 필요할 때 다시 만듭니다.")
                            .setNegativeButton("취소",null)
                            .setPositiveButton("비우기",(d,i)->owner.thumbnailInfo(true)).show());
            cacheLabel=(TextView)((LinearLayout)clearCache.getChildAt(0)).getChildAt(1);
            owner.thumbnailInfo(false);
            addSetting("사용 기록 삭제","재생 및 검색 기록을 포함한 사용 기록을 삭제합니다.",null,()->confirm(true));
            addSetting("설정 초기화","모든 설정을 기본값으로 되돌립니다.",null,()->confirm(false));
            addSetting("버전 기록","LumiPlayer 1.2.0 (v23)",null,null);
        } else if(level==CONTROLS) {
            controlSettings();
        } else {
            readFolders();
            boolean respect=options.getBoolean("nomedia",true),hidden=options.getBoolean("showHidden",false);
            addCheck(".nomedia 인식","폴더 또는 상위 폴더에 .nomedia 파일이 있으면 목록에서 제외합니다.","nomedia",respect);
            addCheck("숨겨진 파일 표시","점(.)으로 시작하는 파일과 폴더를 표시합니다.","showHidden",hidden);
            addSetting("제외한 폴더",excluded.isEmpty()?"제외한 폴더가 없습니다.":"폴더를 선택해 목록에 다시 표시합니다.",
                    excluded.isEmpty()?null:excluded.size()+"개  ›",excluded.isEmpty()?null:this::restoreFolders);
            addCheck("자동 이어보기","재생 위치를 묻지 않고 마지막으로 본 곳부터 재생합니다.",
                    "autoResume",options.getBoolean("autoResume",false));
            addCheck("다음 영상 자동 재생","영상이 끝나면 목록의 다음 영상을 재생합니다.",
                    "autoNext",options.getBoolean("autoNext",true));
            addCheck("백그라운드 오디오 재생","다른 앱을 사용하거나 화면을 꺼도 소리만 계속 재생합니다.",
                    "backgroundAudio",options.getBoolean("backgroundAudio",false));
            addCheck("오디오 중단 후 자동 재개","전화 등으로 잠시 멈춘 영상만 중단이 끝나면 다시 재생합니다.",
                    "resumeAfterInterruption",options.getBoolean("resumeAfterInterruption",false));
        }
    }

    private void controlSettings() {
        for(Controls.Gesture gesture:Controls.Gesture.values()) {
            String[] labels=new String[gesture.choices.size()];
            for(int i=0;i<labels.length;i++)labels[i]=switch(gesture.choices.get(i)) {
                case "seek" -> "좌우 이동";
                case "toggle" -> "재생/일시 정지";
                case "boost" -> "2배속";
                default -> "끄기";
            };
            String current=labels[gesture.choices.indexOf(gesture.setting(options))];
            controlChoice(gesture.title,current,labels,i->options.edit().putString(gesture.key,gesture.choices.get(i)).apply());
        }
        String[] intervals=new String[Controls.INTERVALS.length];
        for(int i=0;i<intervals.length;i++)intervals[i]=Controls.INTERVALS[i]+"초";
        controlChoice("이동 간격",Controls.seekSeconds(options)+"초",intervals,
                i->options.edit().putInt("seekSeconds",Controls.INTERVALS[i]).apply());
        String[] speeds=new String[16];
        for(int i=0;i<speeds.length;i++)speeds[i]=speedLabel((i+1)*.25f);
        controlChoice("기본 재생 속도",speedLabel(Controls.defaultSpeed(options)),speeds,
                i->options.edit().putFloat("defaultSpeed",(i+1)*.25f).apply());
        addCheck("홈 이동 시 자동 PiP","재생 중에 홈으로 이동하면 백그라운드 오디오보다 먼저 작은 창을 엽니다.",
                "autoPip",Controls.autoPip(options));
    }

    private String speedLabel(float rate) {
        return (rate==(int)rate?Integer.toString((int)rate):Float.toString(rate))+"×";
    }

    private void controlChoice(String title,String current,String[] choices,IntConsumer save) {
        addSetting(title,null,current+"  ›",()->dialog().setTitle(title)
                .setSingleChoiceItems(choices,Arrays.asList(choices).indexOf(current),(d,i)->{
                    d.dismiss();
                    save.accept(i);
                    settingsPage(CONTROLS);
                }).setNegativeButton("취소",null).show());
    }

    void cacheInfo(long bytes,boolean cleared) {
        if(cacheLabel!=null)cacheLabel.setText(getResources().getString(R.string.cache_usage,
                android.text.format.Formatter.formatFileSize(owner,bytes)));
        if(cleared)Toast.makeText(owner,"썸네일 캐시를 비웠습니다",Toast.LENGTH_SHORT).show();
    }

    private LinearLayout addSetting(String title,String description,String end,Runnable click) {
        View line=new View(getContext());
        line.setBackgroundColor(dark?0xff35373e:0xffe6e8ed);
        settingsBody.addView(line,-1,dp(1));
        LinearLayout row=new LinearLayout(getContext());
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(52));
        row.setPadding(0,dp(10),0,dp(10));
        LinearLayout labels=new LinearLayout(getContext());
        labels.setOrientation(VERTICAL);
        labels.addView(text(title,16,ink,true));
        if(description!=null) {
            TextView detail=text(description,13,muted,false);
            detail.setPadding(0,dp(3),dp(10),0);
            labels.addView(detail);
        }
        row.addView(labels,new LayoutParams(0,-2,1));
        if(end!=null)row.addView(text(end,end.length()==1?22:14,muted,false));
        if(click!=null)row.setOnClickListener(v->click.run());
        settingsBody.addView(row,-1,-2);
        return row;
    }

    private void addCheck(String title,String detail,String key,boolean checked) {
        CheckBox check=new CheckBox(getContext());
        check.setContentDescription(title);
        check.setChecked(checked);
        check.setButtonTintList(android.content.res.ColorStateList.valueOf(checked?accent:muted));
        LinearLayout row=addSetting(title,detail,null,check::toggle);
        row.addView(check);
        check.setOnCheckedChangeListener((button,on)->{
            options.edit().putBoolean(key,on).apply();
            button.setButtonTintList(android.content.res.ColorStateList.valueOf(on?accent:muted));
            if(key.equals("showHidden") || key.equals("nomedia"))refresh.run();
        });
    }

    private AlertDialog.Builder dialog() {
        return new AlertDialog.Builder(getContext(),dark?android.R.style.Theme_Material_Dialog_Alert:
                android.R.style.Theme_Material_Light_Dialog_Alert);
    }

    private static final int[] DELAYS={2,3,5,10,0};
    static int hideDelay(SharedPreferences prefs) {
        int seconds=prefs.getInt("hideDelay",3);
        for(int delay:DELAYS)if(delay==seconds)return delay;
        return 3;
    }
    private String delayLabel(int seconds) {
        return seconds==0?"계속 표시":seconds+"초";
    }
    private void chooseDelay() {
        String[] labels=new String[DELAYS.length];
        int current=hideDelay(options),selected=0;
        for(int i=0;i<DELAYS.length;i++) {
            labels[i]=delayLabel(DELAYS[i]);
            if(DELAYS[i]==current)selected=i;
        }
        dialog().setTitle("조작 버튼 자동 숨김").setSingleChoiceItems(labels,selected,(d,i)->{
            d.dismiss();
            options.edit().putInt("hideDelay",DELAYS[i]).apply();
            settingsPage(GENERAL);
        }).setNegativeButton("취소",null).show();
    }

    private void chooseTheme() {
        dialog().setTitle("테마").setSingleChoiceItems(THEMES,options.getInt("theme",0),(d,i)->{
            d.dismiss();
            options.edit().putInt("theme",i).apply();
            applyTheme();
        }).setNegativeButton("취소",null).show();
    }

    void applyTheme() {
        dark=owner.applyNativeTheme();
        int oldInk=ink,oldMuted=muted,oldAccent=accent;
        ink=dark?0xfffafafa:0xff1a1a1a;
        muted=dark?0xffa8aeb8:0xff616773;
        accent=dark?0xff72abff:0xff0066ff;
        setBackgroundColor(options.getInt("theme",0)==3?Color.BLACK:dark?0xff191a1c:Color.WHITE);
        recolor(content,oldInk,oldMuted,oldAccent);
        search.setTextColor(ink);
        search.setHintTextColor(muted);
        ((BaseAdapter)list.getAdapter()).notifyDataSetChanged();
        if(settings.getVisibility()==VISIBLE)settingsPage(page);
    }
    private void recolor(View view,int oldInk,int oldMuted,int oldAccent) {
        if(view instanceof TextView) {
            TextView t=(TextView)view;
            int color=t.getCurrentTextColor();
            if(color==oldInk)t.setTextColor(ink);
            else if(color==oldMuted)t.setTextColor(muted);
            else if(color==oldAccent)t.setTextColor(accent);
        } else if(view instanceof ViewGroup) {
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++)recolor(group.getChildAt(i),oldInk,oldMuted,oldAccent);
        }
    }

    private void confirm(boolean clear) {
        dialog().setTitle(clear?"사용 기록을 삭제할까요?":"설정을 초기화할까요?")
                .setMessage(clear?"재생 위치와 재생 및 검색 기록을 삭제합니다. 동영상과 즐겨찾기, 북마크는 유지됩니다.":
                        "재생 속도, 제스처, 화면 비율, 자막 연결과 모양, 음성 트랙과 싱크, 테마, 재생 및 목록 설정을 초기화합니다. 사용 기록, 즐겨찾기, 북마크, 재생목록과 폴더 고정·제외는 유지됩니다.")
                .setNegativeButton("취소",null).setPositiveButton(clear?"기록 삭제":"초기화",(d,i)->{
                    updateOptions(options,clear);
                    // Apply the change to the bundled UI if the device upgrades WebView later.
                    options.edit().putInt("webChanges",options.getInt("webChanges",0)|(clear?1:2)).apply();
                    if(clear) {
                        if(search.getVisibility()==VISIBLE)toggleSearch();
                        else populate();
                    }
                    else {
                        applyTheme();
                        boolean wasRates=needsRates();
                        sort=0;
                        ascending=false;
                        if(wasRates)setRates.accept(false,"");
                        populate();
                        refresh.run();
                    }
                    Toast.makeText(getContext(),clear?"사용 기록을 삭제했습니다":"설정을 초기화했습니다",Toast.LENGTH_SHORT).show();
                }).show();
    }

    static void updateOptions(SharedPreferences options,boolean clear) {
        SharedPreferences.Editor edit=options.edit();
        if(clear) {
            // A later WebView upgrade must not import history that was cleared here.
            edit.putBoolean("webHistoryImported",true);
            for(String key:options.getAll().keySet())
                if(key.startsWith("seen:") || key.startsWith("status:") || key.startsWith("position:"))edit.remove(key);
        } else {
            for(String key:options.getAll().keySet())
                if(key.startsWith("aspect:") || key.startsWith("caption:") || key.startsWith("audio:")
                        || key.startsWith("speed:") || key.startsWith("folderSort:"))edit.remove(key);
            Controls.reset(edit);
            edit.remove("autoResume").remove("autoNext").remove("hideDelay").remove("resumeAfterInterruption");
            edit.remove("sort").remove("ascending").remove("theme").remove("showHidden").remove("nomedia").remove("backgroundAudio");
        }
        edit.apply();
    }
    // Snapshot the queue before the service updates playback history.
    ArrayList<String> playbackOrder(String id) {
        ArrayList<String> result=new ArrayList<>();
        for(JSONObject row:rows)if(!row.has("group"))result.add(row.optString("id"));
        if(!result.contains(id)) {
            result.clear();
            result.add(id);
        }
        return result;
    }

    boolean needsRates() {return sort==8;}
    void historyChanged() {
        if(sort==4 || sort==5)refreshRows();
    }

    private void chooseSort() {
        int[] selected={sort};
        dialog().setTitle("정렬 기준")
            .setSingleChoiceItems(KEYS,sort,(dialog,i)->selected[0]=i)
            .setNeutralButton("취소",null)
            .setNegativeButton("오름차순 ↑",(dialog,i)->applySort(selected[0],true))
            .setPositiveButton("내림차순 ↓",(dialog,i)->applySort(selected[0],false)).show();
    }

    private void applySort(int key,boolean asc) {
        boolean wasRates=needsRates();
        sort=key;
        ascending=asc;
        if(directory.isEmpty())options.edit().putInt("sort",sort).putBoolean("ascending",ascending).apply();
        else options.edit().putInt("folderSort:"+directory,(sort+1)*(ascending?1:-1)).apply();
        populate();
        list.setSelection(0);
        if(wasRates!=needsRates())setRates.accept(needsRates(),directory);
    }

    private String label(JSONObject v) {
        if(sort==9 && v.has("group"))v=v.optJSONObject("representative");
        String name=v.optString("name");
        if(sort==7)return v.optString("path",v.optString("folder")+"/");
        if(sort==9)return name.contains(".")?name.substring(name.lastIndexOf('.')+1):v.optString("mime");
        return name;
    }

    private double value(JSONObject v) {
        if((sort==4 || sort==5 || sort==6 || sort==8) && v.has("group"))v=v.optJSONObject("representative");
        switch(sort) {
            case 2:return v.optLong("size");
            case 3:return v.optDouble("duration",0);
            case 4:return options.getLong("seen:"+v.optString("id"),0);
            case 5:return PlaybackHistory.status(options,v.optString("id"));
            case 6:return (long)v.optInt("width")*v.optInt("height");
            case 8:return v.optInt("fps");
            default:return v.optLong("modified");
        }
    }

    // Folder status follows its most recently played file. Resolution, FPS and type
    // use the first matching file in the requested order, with missing values last.
    private boolean preferForFolder(JSONObject item,JSONObject shown) {
        if(sort==4 || sort==5) {
            long seen=options.getLong("seen:"+item.optString("id"),0);
            long current=options.getLong("seen:"+shown.optString("id"),0);
            // Some imported positions have no playback timestamp.
            return seen>current || (sort==5 && seen==current && value(item)>value(shown));
        }
        if(sort==9) {
            int cmp=collator.compare(label(item),label(shown));
            return ascending?cmp<0:cmp>0;
        }
        if(sort!=6 && sort!=8)return false;
        double candidate=value(item),current=value(shown);
        return candidate>0 && (current==0 || (ascending?candidate<current:candidate>current));
    }

    private void sortRows() {
        sortButton.setText(getResources().getString(R.string.order_label,KEYS[sort],ascending?"↑":"↓"));
        Comparator<JSONObject> order=(a,b)->{
            if(a.has("group")!=b.has("group"))return a.has("group")?-1:1;
            if(a.has("group")) {
                boolean first=pinned.contains(key(a)),second=pinned.contains(key(b));
                if(first!=second)return first?-1:1;
            }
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
        updateSelection();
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
        bg.setCornerRadius(dp(6));bg.setColor(0xff0066ff);
        t.setBackground(bg);t.setGravity(Gravity.CENTER);
        t.setMinHeight(dp(48));t.setPadding(dp(14),0,dp(14),0);
        t.setOnClickListener(v->onClick.run());
        return t;
    }
    private final class Row extends LinearLayout {
        final ImageView thumb;
        volatile String request;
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
            name=text("",16,ink,true);
            detail=text("",13,muted,false);
            for(TextView label:new TextView[]{name,detail}) {
                label.setSingleLine();label.setEllipsize(TextUtils.TruncateAt.END);
                info.addView(label);
            }
            addView(info,new LayoutParams(0,-2,1));
        }
        void bind(JSONObject item) {
            String id=item.optString("id");
            boolean active=selected.contains(key(item));
            setActivated(active);
            setBackgroundColor(active?(dark?0xff173360:0xffedf4ff):Color.TRANSPARENT);
            detail.setTextColor(muted);
            name.setTextColor(active?accent:ink);
            String title=(active?"✓  ":"")+item.optString("name");
            name.setText(title);
            int seconds=item.optInt("duration");
            String folder=item.optString("folder");
            if(item.has("group")) {
                String info=getResources().getString(R.string.folder_videos,item.optInt("count"));
                if(pinned.contains(key(item)))info="고정 · "+info;
                detail.setText(info);
            }
            else {
                String info=seconds>0?getResources().getString(R.string.folder_duration,
                        folder,seconds/60,seconds%60):folder;
                int state=PlaybackHistory.status(options,id);
                boolean fresh=state==PlaybackHistory.UNPLAYED && options.getLong("seen:"+id,0)==0;
                if(sort==5 || fresh || state==PlaybackHistory.COMPLETE) {
                    String status=state==PlaybackHistory.COMPLETE?"✓ 시청 완료":fresh?"● 새 영상":
                            state==PlaybackHistory.IN_PROGRESS?"시청 중":"미재생";
                    info=info.isEmpty()?status:status+" · "+info;
                }
                detail.setText(info);
            }
            String version=library.version(id);
            if(version!=null && version.equals(request))return;
            request=version;
            thumb.setImageResource(R.drawable.launcher);
            executor.execute(()->{
                if(version==null || !version.equals(request))return;
                byte[] bytes=library.thumbnail(id,version,false);
                if(bytes==null)return;
                Bitmap image=BitmapFactory.decodeByteArray(bytes,0,bytes.length);
                thumb.post(()->{if(version.equals(request))thumb.setImageBitmap(image);});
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
