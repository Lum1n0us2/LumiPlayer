package kr.lumi.player;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PictureInPictureParams;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import androidx.media3.common.VideoSize;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.format.DateUtils;
import android.util.Rational;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int ACCESS=10, OPEN=11, CAPTION=13, RESELECT=14;
    private PlaylistDialogs savedLists;
    private int viewRevision;
    private boolean openingExternal;
    private Runnable externalResult;
    private CaptionSession captions;
    private PlaybackMenu playbackMenu;
    private AlertDialog resumeDialog;
    private Runnable pendingPlayback,pendingError;
    private boolean choosingCaption,resumeAfterPicker,rememberCaption;
    private CaptionSession captionPickerTarget;
    private final ExecutorService subtitles=Executors.newSingleThreadExecutor();
    private final ExecutorService frames=Executors.newSingleThreadExecutor();
    private SeekPreview scene;
    private SceneCapture capture;
    private static final int WRITE_SCENE=76;
    private Bitmap pendingScene;
    private boolean savingScene;
    private long nextBatteryCheck;
    private static final String ORIGIN="https://app.lumi.invalid/";
    private static final String READ=Build.VERSION.SDK_INT>=33
            ? Manifest.permission.READ_MEDIA_VIDEO : Manifest.permission.READ_EXTERNAL_STORAGE;
    private static final String LIMITED=Build.VERSION.SDK_INT>=34
            ? Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED : "";
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService images=Executors.newFixedThreadPool(2);
    private volatile Publication published;
    private WebView browser;
    private BasicLibrary basic;
    private BasicPlayer controller;
    private String videoId;
    private int previousOrientation;
    private boolean visible,bound,historyDirty;
    private boolean rotationLocked,touchLocked;
    private PlayerLevels levels;
    private String lastDisplay,lastOptions;
    private PlaybackService playback;
    private boolean enteringPip,autoPipArmed,pipPermitted;
    private int pipWidth,pipHeight;
    private FrameLayout root;
    private WindowPosture posture;
    private final Rect cutout=new Rect();
    private String lastEnvironment;
    private boolean oled;
    private VideoLibrary library;
    private SharedPreferences options;
    private FileActions files;
    private VideoSurface video;
    private boolean ready, active, dark, fullscreen;
    private volatile int generation;
    private boolean watching, dirty, picking, requesting;
    private volatile boolean includeRates;
    private String ratePath="";
    private final Runnable refreshChanges=()->{
        if(active && ready && !picking && !requesting && !files.busy() && video==null)scan(null);
    };
    private final ContentObserver changes=new ContentObserver(ui) {
        @Override public void onChange(boolean selfChange) {
            dirty=true;
            ui.removeCallbacks(refreshChanges);
            ui.postDelayed(refreshChanges,800);
        }
    };
    private boolean scannedOnResume,privateVideo;
    private PrivacyGate gate;
    private BackupDialogs backups;
    private Intent incoming;
    private final java.util.ArrayDeque<Runnable> waiting=new java.util.ArrayDeque<>();

    void whenActive(Runnable task) {
        if(isFinishing() || isDestroyed())return;
        if(active && !PrivacyGate.locked(this))task.run();
        else waiting.add(task);
    }

    void lockScheduleChanged() {
        if(PrivacyGate.locked(this))pendingPlayback=null;
        if(playback!=null)playback.scheduleLock();
    }

    void privacyChanged() {
        if(ready)js("privacyChanged("+new Bridge().readSettings()+")");
        pruneHistory();
    }

    private final Runnable retention=this::pruneHistory;
    private void pruneHistory() {
        ui.removeCallbacks(retention);
        int days=options.getInt("historyDays",0);
        if(days==0)return;
        long now=System.currentTimeMillis();
        int deleted=PlaybackHistory.prune(options,days,now);
        if(basic!=null && deleted>0)basic.historyChanged();
        if(ready)js("privacyPrune("+days+","+now+")");
        if(active)ui.postDelayed(retention,86400000L);
    }


    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        options=getSharedPreferences("basicLibrary",0);
        PlaybackHistory.upgrade(options);
        library=new VideoLibrary(getApplicationContext());
        images.execute(()->BookmarkCache.trim(getApplicationContext()));
        files=new FileActions(this,library,worker,()->scan(null));
        if(state==null)incoming=getIntent();
        root=new FrameLayout(this);
        posture=new WindowPosture(this,this::layoutWindow);
        root.addOnLayoutChangeListener((v,l,t,r,b,oldL,oldT,oldR,oldB)->layoutWindow());
        gate=new PrivacyGate(this,options,root);
        backups=new BackupDialogs(this,options,worker);
        setContentView(root);
        bound=bindService(new Intent(this,PlaybackService.class),connection,BIND_AUTO_CREATE);
        if(Build.VERSION.SDK_INT>=35) {
            root.setOnApplyWindowInsetsListener((view,insets)->{
                int types=WindowInsets.Type.displayCutout()|WindowInsets.Type.ime();
                if(!fullscreen)types|=WindowInsets.Type.systemBars();
                android.graphics.Insets safe=insets.getInsets(types);
                // On edge-to-edge devices a camera cutout should offset the
                // controls, without shifting the whole video to one side.
                if(fullscreen)view.setPadding(0,0,0,0);
                else view.setPadding(safe.left,safe.top,safe.right,safe.bottom);
                int side=fullscreen?Math.max(safe.left,safe.right):0;
                cutout.set(side,fullscreen?safe.top:0,side,fullscreen?safe.bottom:0);
                layoutWindow();
                return WindowInsets.CONSUMED;
            });
        }
        systemBars();
    }

    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    private void buildContent() {
        // Old WebView builds lack parts of the shared stylesheet and can fail
        // during renderer startup. Keep file access and playback independent.
        android.content.pm.PackageInfo provider=WebView.getCurrentWebViewPackage();
        int major=0;
        if(provider!=null && provider.versionName!=null) {
            try { major=Integer.parseInt(provider.versionName.split("[.]")[0]); }
            catch(NumberFormatException ignored) {}
        }
        if(major<105) {useBasicLibrary();return;}
        browser=new WebView(this);
        browser.setBackgroundColor(Color.TRANSPARENT);
        // Only bundled scripts execute. No network permission or navigation.
        browser.getSettings().setJavaScriptEnabled(true);
        browser.getSettings().setDomStorageEnabled(true);
        browser.getSettings().setAllowFileAccess(false);
        browser.getSettings().setAllowContentAccess(false);
        browser.setWebViewClient(new LocalAssets());
        browser.addJavascriptInterface(new Bridge(),"Lumi");
        root.addView(browser);
        browser.loadUrl(ORIGIN+"index.html");
    }

    // Move controls independently of the decoder surface. The library uses both
    // pages in book posture. In tabletop posture the larger page holds the UI.
    private void layoutWindow() {
        if(root==null || root.getWidth()==0)return;
        int[] position=new int[2];
        root.getLocationInWindow(position);
        int x=root.getPaddingLeft()+cutout.left, y=root.getPaddingTop()+cutout.top;
        int w=root.getWidth()-x-root.getPaddingRight()-cutout.right;
        int h=root.getHeight()-y-root.getPaddingBottom()-cutout.bottom;
        Rect hinge=posture.crease(position[0]+x,position[1]+y,w,h);
        Rect margin=new Rect(cutout);
        float density=getResources().getDisplayMetrics().density;
        int gap=Math.round(8*density);
        int left=0,right=0;
        if(hinge!=null && !isInPictureInPictureMode()) {
            if(hinge.height()>hinge.width()) {
                if(browser!=null && Math.min(hinge.left,w-hinge.right)>=280*density) {
                    left=Math.round(hinge.left/density);
                    right=Math.round(hinge.right/density);
                } else if(hinge.left>w-hinge.right)margin.right+=w-hinge.left+gap;
                else margin.left+=hinge.right+gap;
            } else if(hinge.top>h-hinge.bottom)margin.bottom+=h-hinge.top+gap;
            else margin.top+=hinge.bottom+gap;
        }
        place(browser,margin);
        place(basic,margin);
        place(controller,margin);
        if(controller!=null && controller.exploring!=posture.exploring()) {
            controller.exploring=posture.exploring();
            controller.reveal();
        }
        if(browser==null)return;
        float scale=getResources().getConfiguration().fontScale;
        int zoom=Math.round(100*scale);
        if(browser.getSettings().getTextZoom()!=zoom)browser.getSettings().setTextZoom(zoom);
        String config=scale+","+posture.exploring()+","+left+","+right;
        if(ready && !config.equals(lastEnvironment)) {
            lastEnvironment=config;
            js("windowEnvironment("+config+")");
        }
    }
    void fitSheet(android.view.Window window,int width,int height) {
        View decor=getWindow().getDecorView();
        int w=decor.getWidth(),h=decor.getHeight();
        Rect hinge=posture.crease(0,0,w,h);
        android.view.WindowManager.LayoutParams p=window.getAttributes();
        p.x=p.y=0;
        if(hinge!=null) {
            int gap=Math.round(24*getResources().getDisplayMetrics().density);
            if(hinge.height()>hinge.width()) {
                int start=hinge.left,end=w-hinge.right;
                width=Math.min(width,Math.max(start,end)-gap);
                p.x=start>end?(start-w)/2:(w-end)/2;
            } else {
                int start=hinge.top,end=h-hinge.bottom;
                height=Math.min(height,Math.max(start,end)-gap);
                p.y=start>end?(start-h)/2:(h-end)/2;
            }
        }
        p.width=Math.max(width,1);
        p.height=Math.max(height,1);
        window.setAttributes(p);
    }

    private static void place(View view,Rect insets) {
        if(view==null || !(view.getLayoutParams() instanceof FrameLayout.LayoutParams p))return;
        if(p.leftMargin==insets.left && p.topMargin==insets.top &&
                p.rightMargin==insets.right && p.bottomMargin==insets.bottom)return;
        p.setMargins(insets.left,insets.top,insets.right,insets.bottom);
        view.setLayoutParams(p);
    }

    JSONObject folderOptions() {
        try {return new JSONObject(options.getString("folderOptions","{\"pinned\":[],\"excluded\":[]}"));}
        catch(org.json.JSONException invalid) {return new JSONObject();}
    }

    void setFolderOptions(JSONObject settings) {
        if(settings.optJSONArray("pinned")!=null && settings.optJSONArray("excluded")!=null)
            options.edit().putString("folderOptions",settings.toString()).apply();
    }

    void moveFolderSort(String from,String to) {
        JSONObject folders=folderOptions();
        for(String group:new String[]{"pinned","excluded"}) {
            JSONArray paths=folders.optJSONArray(group);
            if(paths==null)continue;
            for(int i=0;i<paths.length();i++) {
                String path=paths.optString(i);
                if(path.startsWith(from)) {
                    try {paths.put(i,to+path.substring(from.length()));}
                    catch(org.json.JSONException invalid) {throw new IllegalStateException(invalid);}
                }
            }
        }
        setFolderOptions(folders);
        SharedPreferences.Editor edit=options.edit();
        String prefix="folderSort:"+from;
        for(String key:options.getAll().keySet()) {
            if(key.startsWith(prefix))
                edit.putInt("folderSort:"+to+key.substring(prefix.length()),options.getInt(key,0)).remove(key);
        }
        edit.apply();
        if(browser!=null)js("moveFolderSort("+JSONObject.quote(from)+","+JSONObject.quote(to)+")");
    }

    private void useBasicLibrary() {
        if(video!=null)command("stop",0);
        if(browser!=null) {
            root.removeView(browser);
            browser.destroy();
            browser=null;
        }
        applyNativeTheme();
        published=null;
        scannedOnResume=false;
        ratePath="";
        basic=new BasicLibrary(this,library,images,files,()->scan(null),this::pickFile,this::requestAccess,
                this::requestBasicVideo,this::requestRates);
        includeRates=basic.needsRates();
        root.addView(basic);
        layoutWindow();
        ready=true;
        if(active)loadLibrary();
    }

    final class LocalAssets extends WebViewClient {
        static final java.util.regex.Pattern UI_ASSET=java.util.regex.Pattern.compile(
                "index\\.html|mark\\.svg|(style|layout|recent|density|player-controls)\\.css|(layout|backup|library|icons|scene|player|video-display|view-options|management|playlists)\\.js");
        @Override public boolean onRenderProcessGone(WebView view,android.webkit.RenderProcessGoneDetail detail) {
            if(view==browser && !isDestroyed())useBasicLibrary();
            return true;
        }
        @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            return true;
        }
        @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
            Uri u=req.getUrl();
            if(u.toString().startsWith(ORIGIN)) {
                String path=u.getPath().substring(1);
                try {
                    if(path.startsWith("thumb/")) {
                        byte[] data=library.thumbnail(path.substring(6),u.getQueryParameter("v"),"1".equals(u.getQueryParameter("large")));
                        if(data!=null) return new WebResourceResponse("image/jpeg",null,200,"OK",
                                java.util.Collections.singletonMap("Cache-Control","no-store"),new ByteArrayInputStream(data));
                    }
                    if(UI_ASSET.matcher(path).matches()) {
                        String type=path.endsWith(".js")?"application/javascript":path.endsWith(".css")?
                                "text/css":path.endsWith(".svg")?"image/svg+xml":"text/html";
                        return new WebResourceResponse(type,"utf-8",getAssets().open(path));
                    }
                } catch(IOException ignored) {}
            }
            return new WebResourceResponse("text/plain","utf-8",404,"Not Found",null,null);
        }
    }

    private void js(String code) {
        if(!isDestroyed() && browser!=null) browser.evaluateJavascript(code,null);
    }
    private boolean allowed(String permission) {
        return checkSelfPermission(permission)==PackageManager.PERMISSION_GRANTED;
    }
    private boolean hasLimitedAccess() {
        return Build.VERSION.SDK_INT>=34 && allowed(LIMITED);
    }
    private void loadLibrary() {
        if(!active || !ready || requesting || picking || files.busy())return;
        if(openingExternal) {
            deliverExternal();
            return;
        }
        if(video!=null || pendingPlayback!=null || library.external!=null)return;
        if(!allowed(READ) && !hasLimitedAccess() && !getPreferences(0).getBoolean("asked",false)) {
            requestAccess();
            return;
        }
        if(!scannedOnResume)scan(null,dirty || !watching);
    }

    List<String> queueCandidates() {
        List<String> ids=new ArrayList<>();
        Publication snapshot=published;
        if(snapshot==null)return ids;
        for(int i=0;i<snapshot.rows.length();i++) {
            String id=snapshot.rows.optJSONObject(i).optString("id");
            if(library.listed(id))ids.add(id);
        }
        return ids;
    }

    boolean inLibrary(String id) {
        return library.find(id)!=null;
    }

    String videoTitle(String id) {
        VideoLibrary.Target target=library.target(id);
        return target==null || !library.listed(id)?"사용할 수 없는 영상":target.name;
    }

    void playlists(List<String> ids) {
        if(!active || video!=null || files.busy() || openingExternal)return;
        if(savedLists!=null)savedLists.dismiss();
        savedLists=new PlaylistDialogs(this,options,dark);
        savedLists.open(ids);
    }

    void playSaved(String id,List<String> order) {
        requestVideo(id,0,new ArrayList<>(order),false,false,true);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if(active && !PrivacyGate.locked(this))receiveIntent(intent);
        else if(Intent.ACTION_VIEW.equals(intent.getAction()))incoming=intent;
    }

    private void receiveIntent(Intent intent) {
        if(intent==null || !Intent.ACTION_VIEW.equals(intent.getAction()))return;
        // A return from Recents must not replay a stale, possibly revoked grant.
        setIntent(new Intent(this,MainActivity.class).setAction(Intent.ACTION_MAIN));
        if((intent.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)==0)
            openExternal(intent.getData(),intent.getType());
    }

    private void openExternal(Uri uri,String type) {
        int revision=++viewRevision;
        openingExternal=true;
        externalResult=null;
        pendingError=pendingPlayback=null;
        if(savedLists!=null)savedLists.dismiss();
        if(resumeDialog!=null) {resumeDialog.dismiss();resumeDialog=null;}
        worker.execute(()->{
            try {
                ExternalVideo file=ExternalVideo.inspect(getContentResolver(),uri,type);
                ui.post(()->externalReady(revision,()->{
                    if(video!=null)closePlayer();
                    library.external=file;
                    requestVideo(file.id,0,java.util.Collections.singletonList(file.id),true);
                }));
            } catch(IOException | RuntimeException error) {
                ui.post(()->externalReady(revision,()->externalError(error)));
            }
        });
    }

    private void externalReady(int revision,Runnable result) {
        if(revision!=viewRevision || isDestroyed() || isFinishing())return;
        externalResult=result;
        deliverExternal();
    }

    private void deliverExternal() {
        if(!active || !ready || requesting || picking || files.busy() || externalResult==null)return;
        Runnable result=externalResult;
        externalResult=null;
        openingExternal=false;
        result.run();
    }

    private void externalError(Throwable error) {
        int code=error instanceof androidx.media3.common.PlaybackException ex?ex.errorCode:0;
        PlaybackIssue issue=PlaybackIssue.classify(code,error);
        String message=issue==PlaybackIssue.PERMISSION || issue==PlaybackIssue.MISSING?
                "동영상 접근 권한이 만료되었거나 파일을 찾을 수 없습니다. 파일을 다시 선택해 주세요.":
                "읽을 수 있는 동영상 파일을 선택해 주세요.";
        pendingError=()->new AlertDialog.Builder(this).setTitle("외부 동영상을 열 수 없습니다")
                .setMessage(message).setNegativeButton("닫기",null)
                .setPositiveButton("파일 다시 선택",(d,i)->{
                    Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("video/*")
                            .addCategory(Intent.CATEGORY_OPENABLE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    try {
                        picking=true;
                        startActivityForResult(intent,RESELECT);
                    } catch(ActivityNotFoundException unavailable) {
                        picking=false;
                        Toast.makeText(this,"파일 선택기를 열 수 없습니다.",Toast.LENGTH_SHORT).show();
                    }
                }).show();
        if(published==null && video==null)scan(null);
        showPendingError();
    }

    private void requestAccess() {
        if(requesting)return;
        if(allowed(READ) || (getPreferences(0).getBoolean("asked",false)
                && !hasLimitedAccess() && !shouldShowRequestPermissionRationale(READ))) {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+getPackageName())));
        } else {
            requesting=true;
            getPreferences(0).edit().putBoolean("asked",true).apply();
            requestPermissions(Build.VERSION.SDK_INT>=34?new String[]{READ,LIMITED}:new String[]{READ},ACCESS);
        }
    }
    private void requestRates(boolean enabled,String path) {
        String scope=path==null?"":path;
        boolean changed=includeRates!=enabled || !ratePath.equals(scope);
        includeRates=enabled;
        ratePath=scope;
        if(changed && enabled)scan(null,false);
    }
    private void scan(Uri picked) {scan(picked,true);}
    private void scan(Uri picked,boolean verify) {
        if(files.busy()){dirty=true;return;}
        if(openingExternal)deliverExternal();
        scannedOnResume=true;
        dirty=false;
        ui.removeCallbacks(refreshChanges);
        if(watching && !allowed(READ) && !hasLimitedAccess()) {
            getContentResolver().unregisterContentObserver(changes);
            watching=false;
        }
        if(!watching && (allowed(READ)||hasLimitedAccess())) {
            try {
                getContentResolver().registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,true,changes);
                watching=true;
            } catch(SecurityException ignored) {
                // A settings change can revoke permission between the check and registration.
            }
        }
        final int revision=++generation;
        final boolean rates=includeRates;
        final String scope=ratePath;
        final ListFilter filter=new ListFilter(options.getBoolean("nomedia",true),options.getBoolean("showHidden",false));
        final String access=allowed(READ)?"full":hasLimitedAccess()?"limited":"denied";
        worker.execute(()->{
            try {
                if(revision!=generation && picked==null)return;
                JSONArray rows=library.scan(access,picked,filter,verify,
                        ()->generation!=revision || Thread.currentThread().isInterrupted());
                String id=library.getSelectedId();
                if(revision!=generation || isDestroyed())return;
                publishRows(rows,access,revision,picked!=null?id:null);
                if(rates && includeRates && library.hasMissingRates(rows,scope)) {
                    JSONArray enriched=library.withFrameRates(rows,scope,
                            ()->!includeRates || generation!=revision || Thread.currentThread().isInterrupted());
                    if(enriched.length()==rows.length())publishRows(enriched,access,revision,null);
                }
                if(picked!=null && id==null) {
                    Throwable error=library.getSelectedError();
                    ui.post(()->{
                        if(revision==generation && !isDestroyed())
                            reportError(error,null,()->scan(picked));
                    });
                }
            } catch(Exception error) {
                ui.post(()->{
                    if(revision!=generation || isDestroyed())return;
                    published=null;
                    if(basic!=null)basic.show(new JSONArray(),"error");
                    else js("libraryLoaded([],'error')");
                    if(picked!=null)reportError(error,null,()->scan(picked));
                });
            }
        });
    }

    // Published rows are immutable. VideoLibrary reuses the same object until a file or its metadata changes.
    private static final class Publication {
        final JSONArray rows;
        final String access;
        final Map<String,JSONObject> entries=new HashMap<>();
        Publication(JSONArray rows,String access) {
            this.rows=rows;
            this.access=access;
            for(int i=0;i<rows.length();i++) {
                JSONObject item=rows.optJSONObject(i);
                entries.put(item.optString("id"),item);
            }
        }
    }

    private String sendRows(JSONArray rows,int revision) {
        // Avoid a multi-megabyte JavaScript expression on large first loads.
        if(rows.length()<=400)return rows.toString();
        for(int i=0;i<rows.length();i+=400) {
            if(revision!=generation || isDestroyed())break;
            JSONArray part=new JSONArray();
            for(int n=i;n<Math.min(rows.length(),i+400);n++)part.put(rows.opt(n));
            String code="libraryPart("+part+","+(i==0)+")";
            ui.post(()->{if(revision==generation && !isDestroyed())js(code);});
        }
        return "takeLibraryParts()";
    }

    private void publishRows(JSONArray rows,String access,int revision,String playId) {
        if(revision!=generation || isDestroyed())return;
        Publication old=published;
        boolean same=old!=null && rows==old.rows && access.equals(old.access);
        Publication next=same?old:new Publication(rows,access);
        JSONArray updates=new JSONArray(),removed=new JSONArray();
        if(!same && old!=null) {
            for(Map.Entry<String,JSONObject> e:next.entries.entrySet())
                if(e.getValue()!=old.entries.get(e.getKey()))updates.put(e.getValue());
            for(String id:old.entries.keySet())if(!next.entries.containsKey(id))removed.put(id);
        }
        boolean changed=old==null || !access.equals(old.access) || updates.length()>0 || removed.length()>0;
        String message;
        if(!changed || basic!=null)message="";
        else if(old==null)message="libraryLoaded("+sendRows(rows,revision)+",'"+access+"')";
        else message="libraryDelta("+sendRows(updates,revision)+","+removed+",'"+access+"')";
        ui.post(()->{
            if(revision!=generation || isDestroyed())return;
            published=next;
            boolean restore=playId==null && video==null && playback!=null && playback.backgroundActive()
                    && active && !PrivacyGate.locked(this) && library.listed(playback.id());
            if(basic!=null) {
                if(changed)basic.show(rows,access);
                if(playId!=null)requestBasicVideo(playId);
            } else {
                String code=(options.contains("fileChanges")?"applyFileChanges();":"")+message;
                if(playId!=null)code+=";navigate(1);playVideo(byId("+JSONObject.quote(playId)+"))";
                if(!code.isEmpty())js(code);
            }
            if(restore && !openingExternal)showVideo(library.target(playback.id()),playback.position());
        });
    }
    void thumbnailInfo(boolean clear) {
        images.execute(()->{
            if(clear) {
                library.cache.clear();
                BookmarkCache.clear(getApplicationContext());
            }
            long bytes=library.cache.bytes()+BookmarkCache.bytes(getApplicationContext());
            ui.post(()->{
                if(isDestroyed())return;
                if(basic!=null)basic.cacheInfo(bytes,clear);
                else js("cacheInfo("+bytes+","+clear+")");
            });
        });
    }
    private void pickFile() {
        Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("video/*")
                .addCategory(Intent.CATEGORY_OPENABLE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try { picking=true; startActivityForResult(intent,OPEN); }
        catch(ActivityNotFoundException e) {
            picking=false;
            Toast.makeText(this,"파일 선택기를 열 수 없습니다",Toast.LENGTH_SHORT).show();
        }
    }
    void pickCaption(boolean remember) {
        if(captions==null || !active || picking)return;
        Intent picker=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
                .addCategory(Intent.CATEGORY_OPENABLE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        rememberCaption=remember && captions.canRemember();
        if(rememberCaption)picker.addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        // Providers use unrelated MIME types (including plain text) for subtitle files.
        try {
            startActivityForResult(picker,CAPTION);
            captionPickerTarget=captions;
            picking=choosingCaption=true;
            resumeAfterPicker=playback.playing();
            command("pause",0);
        } catch(ActivityNotFoundException e) {
            Toast.makeText(this,"자막 파일 선택기를 열 수 없습니다",Toast.LENGTH_SHORT).show();
        }
    }

    void captionInset(double fraction) {
        if(captions==null || !Double.isFinite(fraction))return;
        int bottom=(int)Math.round(root.getHeight()*Math.min(.55,Math.max(0,fraction)));
        captions.view.setPadding(0,0,0,bottom);
    }

    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if(gate.result(request,result))return;
        whenActive(()->handleResult(request,result,data));
    }

    private void handleResult(int request,int result,Intent data) {
        if(backups.result(request,result,data))return;
        if(request==CAPTION) {
            choosingCaption=false;
            if(captions!=null && captions==captionPickerTarget && result==RESULT_OK && data!=null && data.getData()!=null)
                captions.selected(data.getData(),rememberCaption,data.getFlags());
            captionPickerTarget=null;
            rememberCaption=false;
            return;
        }
        if(request==RESELECT) {
            picking=false;
            if(result==RESULT_OK && data!=null && data.getData()!=null)openExternal(data.getData(),"video/*");
            return;
        }
        if(request!=OPEN) {files.result(request,result,data);return;}
        Uri uri=result==RESULT_OK && data!=null?data.getData():null;
        if(uri!=null) {
            try {getContentResolver().takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);}
            catch(SecurityException ignored) {}
            scan(uri);
        }
    }
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] results) {
        super.onRequestPermissionsResult(request,permissions,results);
        whenActive(()->permissionReceived(request,results));
    }
    private void permissionReceived(int request,int[] results) {
        if(request==WRITE_SCENE) {
            Bitmap pending=pendingScene;
            pendingScene=null;
            if(pending==null)return;
            if(allowed(Manifest.permission.WRITE_EXTERNAL_STORAGE))saveScene(pending);
            else {
                pending.recycle();
                Toast.makeText(this,"사진 저장 권한이 없어 장면을 저장하지 않았습니다.",Toast.LENGTH_LONG).show();
            }
            return;
        }
        files.permissionResult(request,results);
        if(request==ACCESS) {
            requesting=false;
            if(ready)scan(null);
        }
    }

    JSONArray backupRows() {
        JSONArray visibleRows=new JSONArray();
        Publication snapshot=published;
        if(snapshot!=null)for(int i=0;i<snapshot.rows.length();i++) {
            JSONObject row=snapshot.rows.optJSONObject(i);
            if(library.listed(row.optString("id")))visibleRows.put(row);
        }
        return visibleRows;
    }
    boolean basicMode() {return basic!=null;}
    void stageRestore(String id,JSONObject patch,java.util.function.Consumer<Boolean> result) {
        if(basicMode()){result.accept(true);return;}
        browser.evaluateJavascript("stageRestore("+JSONObject.quote(id)+",JSON.parse("+
                JSONObject.quote(patch.toString())+"))",value->{
            if(!isDestroyed())result.accept("true".equals(value));
        });
    }
    void finishRestore(boolean success) {
        if(basicMode()) {
            if(success)recreate();
            return;
        }
        browser.evaluateJavascript("finishRestore()",value->{
            if(success && browser!=null && !isDestroyed()) {
                ready=false;
                generation++;
                browser.reload();
            }
        });
    }
    void basicPrivacy() {
        boolean locked=PrivacyGate.enabled(this);
        String[] entries={"앱 잠금 "+(locked?"끄기":"켜기"),"앱을 벗어난 뒤 잠금",
                "최근 앱 미리보기 "+(options.getBoolean("hideRecents",false)?"허용":"가리기"),
                "기록 보관 기간","백업 내보내기","백업 복원","개인정보 보호 안내"};
        new AlertDialog.Builder(this).setTitle("개인정보 보호와 백업").setItems(entries,(dialog,index)->{
            switch(index) {
                case 0: gate.update("appLock",locked?0:1);break;
                case 1: choosePrivacy("lockMinutes",entries[index],new String[]{"즉시","1분 후","5분 후"},new int[]{0,1,5});break;
                case 2: gate.update("hideRecents",options.getBoolean("hideRecents",false)?0:1);break;
                case 3: choosePrivacy("historyDays",entries[index],new String[]{"계속 보관","7일","30일","90일"},new int[]{0,7,30,90});break;
                case 4: case 5: backups.start(index==4,options.getString("pendingRestore","{}"));break;
                default: new AlertDialog.Builder(this).setTitle("개인정보 보호 안내")
                        .setMessage("앱 잠금은 LumiPlayer 화면을 보호합니다. 다른 파일 관리자는 원본 영상에 접근할 수 있습니다. 앱 잠금을 사용하면 화면 캡처와 PiP가 차단됩니다. 즐겨찾기와 화면 배치를 모두 사용하려면 Android System WebView를 업데이트하세요.")
                        .setPositiveButton("확인",null).show();
            }
        }).show();
    }
    private void choosePrivacy(String key,String title,String[] labels,int[] values) {
        int selected=0;
        for(int i=0;i<values.length;i++)if(values[i]==options.getInt(key,0))selected=i;
        new AlertDialog.Builder(this).setTitle(title).setSingleChoiceItems(labels,selected,(d,i)->{
            d.dismiss();
            gate.update(key,values[i]);
        }).show();
    }

    private final class Bridge {
        @JavascriptInterface public String pendingRestore(){return options.getString("pendingRestore","");}
        @JavascriptInterface public void acknowledgeRestore(String id){
            if(id.equals(lastRestore()))options.edit().remove("pendingRestore").apply();
        }
        @JavascriptInterface public void playPrivate(String id) {ui.post(()->requestPrivate(id));}
        @JavascriptInterface public void privacy(String key,int value) {
            ui.post(()->{if(active && video==null)gate.update(key,value);});
        }
        @JavascriptInterface public String lastRestore() {return options.getString("lastRestore","");}
        @JavascriptInterface public void backup(boolean exporting,String web) {
            ui.post(()->{if(active && !files.busy() && video==null)backups.start(exporting,web);});
        }
        @JavascriptInterface public void initialize(boolean rates) {
            ui.post(()->{published=null;includeRates=rates;ready=true;lastEnvironment=null;layoutWindow();scannedOnResume=false;pruneHistory();loadLibrary();});
        }
        @JavascriptInterface public void thumbnails(boolean clear) {ui.post(()->thumbnailInfo(clear));}
        @JavascriptInterface public void refresh(){ui.post(()->scan(null));}
        @JavascriptInterface public void frameRates(boolean enabled,String path) {
            ui.post(()->requestRates(enabled,path));
        }
        @JavascriptInterface public void edit(boolean folder,String key,boolean delete) {
            ui.post(()->{if(video==null && active)files.edit(folder,key,delete);});
        }
        @JavascriptInterface public String takeFileChanges() {return VideoState.changes(options);}
        @JavascriptInterface public void savedFileChanges(String changes) {VideoState.acknowledge(options,changes);}
        @JavascriptInterface public String folderOptions() {return MainActivity.this.folderOptions().toString();}
        @JavascriptInterface public void setFolderOptions(String data) {
            try { MainActivity.this.setFolderOptions(new JSONObject(data)); }
            catch(org.json.JSONException ignored) {}
        }
        @JavascriptInterface public void batch(String action,String selection,boolean includesFolder) {
            ArrayList<String> ids=new ArrayList<>();
            try {
                JSONArray selected=new JSONArray(selection);
                for(int i=0;i<selected.length();i++)ids.add(selected.getString(i));
            } catch(org.json.JSONException invalid) {return;}
            ui.post(()->{if(active && video==null)files.batch(action,ids,includesFolder);});
        }
        @JavascriptInterface public boolean importHistory(String records) {
            return PlaybackHistory.importWeb(options,records);
        }
        @JavascriptInterface public String readHistory() {
            return PlaybackHistory.snapshot(options);
        }
        @JavascriptInterface public boolean clearHistory(String id) {
            return PlaybackHistory.clear(options,id);
        }
        @JavascriptInterface public void playlists(String selection) {
            List<String> ids=new ArrayList<>();
            try {
                JSONArray rows=new JSONArray(selection);
                for(int i=0;i<rows.length();i++)ids.add(rows.getString(i));
            } catch(org.json.JSONException invalid) {return;}
            ui.post(()->MainActivity.this.playlists(ids));
        }
        @JavascriptInterface public void saveControls(String data) {
            try {Controls.save(options,new JSONObject(data));}
            catch(org.json.JSONException invalid) {return;}
        }
        @JavascriptInterface public String readSettings() {
            JSONObject data=new JSONObject();
            try {
                Controls.read(options,data);
                data.put("appLock",PrivacyGate.enabled(MainActivity.this));
                data.put("lockMinutes",options.getInt("lockMinutes",0));
                data.put("hideRecents",options.getBoolean("hideRecents",false));
                data.put("historyDays",options.getInt("historyDays",0));
                // Preserve the existing WebView theme until it has been shared with the fallback UI.
                if(options.contains("theme"))data.put("theme",options.getInt("theme",0));
                data.put("backgroundAudio",options.getBoolean("backgroundAudio",false));
                data.put("resumeAfterInterruption",options.getBoolean("resumeAfterInterruption",false));
                data.put("autoResume",options.getBoolean("autoResume",false));
                data.put("autoNext",options.getBoolean("autoNext",true));
                data.put("hideDelay",BasicLibrary.hideDelay(options));
                data.put("nomedia",options.getBoolean("nomedia",true));
                data.put("showHidden",options.getBoolean("showHidden",false));
            } catch(org.json.JSONException e) {throw new IllegalStateException(e);}
            return data.toString();
        }
        @JavascriptInterface public void saveSettings(int theme,boolean nomedia,boolean hidden,boolean audio,
                                                     boolean resume,boolean next,int hideDelay,boolean interruption) {
            if(theme<0 || theme>3)return;
            boolean changed=nomedia!=options.getBoolean("nomedia",true) || hidden!=options.getBoolean("showHidden",false);
            options.edit().putInt("theme",theme).putBoolean("nomedia",nomedia).putBoolean("showHidden",hidden)
                    .putBoolean("backgroundAudio",audio).putBoolean("autoResume",resume)
                    .putBoolean("autoNext",next).putInt("hideDelay",hideDelay)
                    .putBoolean("resumeAfterInterruption",interruption).apply();
            if(changed)ui.post(()->scan(null));
        }
        @JavascriptInterface public void updateSettings(boolean clear) {
            BasicLibrary.updateOptions(options,clear);
            if(!clear)ui.post(()->scan(null));
        }
        @JavascriptInterface public int takeSettingsChanges() {
            android.content.SharedPreferences prefs=getSharedPreferences("basicLibrary",0);
            int changes=prefs.getInt("webChanges",0);
            if(changes!=0)prefs.edit().remove("webChanges").apply();
            return changes;
        }
        @JavascriptInterface public void pick(){ui.post(MainActivity.this::pickFile);}
        @JavascriptInterface public void grant(){ui.post(MainActivity.this::requestAccess);}
        @JavascriptInterface public void theme(boolean value,boolean black){ui.post(()->{dark=value;oled=black;systemBars();});}
        @JavascriptInterface public void play(String id,int position,String playlist,boolean resume) {
            List<String> ids=new ArrayList<>();
            try {
                JSONArray order=new JSONArray(playlist);
                for(int i=0;i<order.length();i++) {
                    String key=order.optString(i);
                    if(library.listed(key))ids.add(key);
                }
            } catch(org.json.JSONException ignored) {return;}
            ui.post(()->requestVideo(id,position,ids,resume));
        }
        @JavascriptInterface public void control(String action,double value){ui.post(()->command(action,value));}
        @JavascriptInterface public void preview(String id,int ms,int origin,boolean hold) {
            ui.post(()->{if(videoId!=null && videoId.equals(id))previewScene(ms,origin,hold);});
        }
        @JavascriptInterface public void inset(String id,double fraction) {
            ui.post(()->{if(videoId!=null && videoId.equals(id))captionInset(fraction);});
        }
        @JavascriptInterface public void level(String id,boolean volume,double distance,boolean first) {
            ui.post(()->{
                if(videoId!=null && videoId.equals(id))adjustLevel(volume,distance,first);
            });
        }
        @JavascriptInterface public void transform(String id,double factor,double x,double y,double nextX,double nextY) {
            ui.post(()->{
                if(browser!=null && video!=null && videoId.equals(id))
                    MainActivity.this.transform(browser,factor,x*browser.getWidth(),y*browser.getHeight(),
                            nextX*browser.getWidth(),nextY*browser.getHeight());
            });
        }
        @JavascriptInterface public void finishApp(){ui.post(MainActivity.this::finish);}
    }

    boolean applyNativeTheme() {
        int theme=options.getInt("theme",0);
        boolean systemDark=(getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)==Configuration.UI_MODE_NIGHT_YES;
        oled=theme==3;
        dark=oled || theme==2 || (theme==0 && systemDark);
        systemBars();
        return dark;
    }

    @Override public void onConfigurationChanged(Configuration next) {
        super.onConfigurationChanged(next);
        layoutWindow();
        cancelInput();
        if(basic!=null)basic.applyTheme();
        else systemBars();
    }

    private void systemBars() {
        boolean night=dark || video!=null;
        boolean immersive=fullscreen && !isInPictureInPictureMode();
        int color=oled?Color.BLACK:video!=null?Color.rgb(13,15,19):night?Color.rgb(25,26,28):Color.WHITE;
        root.setBackgroundColor(color);
        getWindow().setStatusBarColor(color);
        getWindow().setNavigationBarColor(color);
        if(Build.VERSION.SDK_INT>=30) {
            WindowInsetsController bars=getWindow().getInsetsController();
            if(bars==null)return;
            int light=WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS|WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            bars.setSystemBarsAppearance(night?0:light,light);
            if(immersive) {
                bars.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                bars.hide(WindowInsets.Type.systemBars());
            } else if(!isInPictureInPictureMode())bars.show(WindowInsets.Type.systemBars());
            root.requestApplyInsets();
        } else {
            int flags=night?0:View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            if(immersive)flags|=View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    |View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
            getWindow().getDecorView().setSystemUiVisibility(flags);
        }
    }

    private void setFullscreen(boolean value) {
        if(fullscreen==value)return;
        fullscreen=value;
        if(!rotationLocked)updateOrientation();
        systemBars();
        if(controller!=null)controller.setFullscreen(value);
        else if(video!=null)js("fullscreenChanged("+value+")");
    }
    private void updateOrientation() {
        setRequestedOrientation(rotationLocked?ActivityInfo.SCREEN_ORIENTATION_LOCKED:
                fullscreen?ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE:previousOrientation);
    }
    private void displayChanged() {
        if(video==null)return;
        VideoGeometry f=video.frame;
        int percent=(int)Math.round(f.zoom*100);
        String state=f.mode+","+rotationLocked+","+percent+","+f.canPan()+","+f.adjusted();
        if(state.equals(lastDisplay))return;
        lastDisplay=state;
        if(controller!=null)controller.display(f.mode,rotationLocked,percent,f.adjusted());
        else js("displayChanged("+JSONObject.quote(videoId)+","+state+")");
    }
    boolean canCapture() {
        return active && visible && !isDestroyed() && !isFinishing() && !PrivacyGate.locked(this)
                && !enteringPip && !isInPictureInPictureMode() && video!=null && playback!=null && playback.ready();
    }
    void captureBookmark(java.util.function.Consumer<Bitmap> done) {
        if(capture==null)done.accept(null);
        else capture.bookmark(done);
    }
    void saveScene(Bitmap frame) {
        if(pendingScene!=null || savingScene) {
            frame.recycle();
            Toast.makeText(this,"이전 장면을 저장하고 있습니다.",Toast.LENGTH_SHORT).show();
            return;
        }
        if(Build.VERSION.SDK_INT<29 && !allowed(Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
            pendingScene=frame;
            try {requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE},WRITE_SCENE);}
            catch(RuntimeException denied) {
                pendingScene=null;
                frame.recycle();
                Toast.makeText(this,"사진 저장 권한을 요청할 수 없습니다.",Toast.LENGTH_LONG).show();
            }
            return;
        }
        savingScene=true;
        images.execute(()->{
            String result;
            try {
                String path=SceneGallery.save(getApplicationContext(),frame);
                result="장면을 저장했습니다.\n"+path;
            } catch(IOException | RuntimeException | OutOfMemoryError failure) {
                result="장면 저장에 실패했습니다. 저장 공간과 권한을 확인해 주세요.";
            } finally {frame.recycle();}
            String message=result;
            ui.post(()->{
                savingScene=false;
                whenActive(()->Toast.makeText(this,message,Toast.LENGTH_LONG).show());
            });
        });
    }

    boolean canPan() {return video!=null && video.frame.canPan();}

    void adjustLevel(boolean volume,double distance,boolean first) {
        if(video==null || !active || touchLocked || !Double.isFinite(distance))return;
        if(levels==null)levels=new PlayerLevels(this);
        int percent=levels.adjust(volume,distance,first);
        if(controller!=null)controller.showLevel(volume,percent);
        else js("levelChanged("+JSONObject.quote(videoId)+","+volume+","+percent+")");
    }

    private void setTouchLocked(boolean locked) {
        if(locked==touchLocked)return;
        cancelInput();
        touchLocked=locked;
        if(controller!=null)controller.setTouchLocked(locked);
        else js("touchLockChanged("+JSONObject.quote(videoId)+","+locked+")");
    }

    boolean holdSpeed(boolean enable) {
        if(enable && (!active || touchLocked || video==null))return false;
        return playback!=null && playback.ready() && playback.boost(enable);
    }
    void previewScene(int ms,int origin,boolean hold) {
        if(scene==null)return;
        if(ms<0)scene.dismiss();
        else if(active && visible && !touchLocked && !enteringPip && !isInPictureInPictureMode())
            scene.show(ms,Math.max(0,origin),hold);
    }
    private void cancelInput() {
        if(video==null)return;
        if(scene!=null)scene.dismiss();
        holdSpeed(false);
        if(controller!=null)controller.cancelInput();
        else js("cancelGesture()");
    }

    void transform(View overlay,double factor,double x,double y,double nextX,double nextY) {
        if(video==null || !visible || touchLocked)return;
        // Convert overlay coordinates to the video centre, including any cutout margins.
        double cx=video.getLeft()+video.getWidth()*.5-overlay.getLeft();
        double cy=video.getTop()+video.getHeight()*.5-overlay.getTop();
        video.transform(factor,x-cx,y-cy,nextX-cx,nextY-cy);
    }
    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if(!focused)cancelInput();
        if(focused && fullscreen)systemBars();
    }

    private final ServiceConnection connection=new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name,IBinder binder) {
            playback=((PlaybackService.LocalBinder)binder).service();
            playback.scheduleLock();
            playback.observe(new PlaybackService.Listener() {
                @Override public boolean screenVisible() {
                    return visible && (active || !PrivacyGate.enabled(MainActivity.this));
                }
                @Override public void track(VideoLibrary.Target item,int start) {showVideo(item,start);}
                @Override public void changed() {sync();}
                @Override public void historyChanged(String id) {
                    if(basic!=null)historyDirty=true;
                    else if(ready)js("nativeHistory("+JSONObject.quote(id)+","
                            +PlaybackHistory.position(options,id)/1000d+","+options.getLong("seen:"+id,0)
                            +","+PlaybackHistory.status(options,id)+")");
                }
                @Override public void timerExpired() {
                    resumeAfterPicker=false;
                    if(active)Toast.makeText(MainActivity.this,"취침 타이머로 재생을 멈췄습니다",Toast.LENGTH_SHORT).show();
                }
                @Override public void close(boolean failed) {
                    if(failed)failure();
                    else closePlayer();
                }
            });
            if(pendingPlayback!=null)startPendingPlayback();
            else if(playback.backgroundActive() && active && ready)scan(null);
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            playback=null;
            if(video!=null)failure();
        }
    };

    private void startPendingPlayback() {
        if(!active || playback==null || pendingPlayback==null)return;
        Runnable start=pendingPlayback;
        pendingPlayback=null;
        start.run();
    }

    private void failure() {
        if(privateVideo || playback!=null && playback.privatePlayback()) {
            closePlayer();
            if(active)Toast.makeText(this,"기록 없이 재생할 수 없습니다.",Toast.LENGTH_SHORT).show();
            return;
        }
        String id=playback==null?videoId:playback.id();
        Throwable error=playback==null?null:playback.failure();
        List<String> order=playback==null?new ArrayList<>():playback.activeOrder();
        int attempted=playback==null?PlaybackHistory.position(options,id):playback.retryPosition();
        boolean external=ExternalVideo.temporary(id);
        closePlayer();
        if(external) {
            externalError(error);
            return;
        }
        Runnable retry=id==null || library.find(id)==null?null:()->requestVideo(id,attempted,order,true,true);
        reportError(error,id,retry);
    }

    private void reportError(Throwable error,String id,Runnable retry) {
        int code=error instanceof androidx.media3.common.PlaybackException ex?ex.errorCode:0;
        PlaybackIssue issue=PlaybackIssue.classify(code,error);
        Publication snapshot=published;
        JSONObject row=id==null || snapshot==null?null:snapshot.entries.get(id);
        VideoLibrary.Target file=id==null?null:library.target(id);
        if(row==null && file!=null)row=new JSONObject(java.util.Collections.singletonMap("name",file.name));
        JSONObject info=row;
        pendingError=()->PlaybackErrorDialog.show(this,dark,issue,info,this::pickFile,retry);
        showPendingError();
    }

    private void showPendingError() {
        if(!active || isDestroyed() || isFinishing() || isInPictureInPictureMode() || pendingError==null)return;
        Runnable show=pendingError;
        pendingError=null;
        show.run();
    }
    private void closePlayer() {
        if(video!=null)sync();
        command("stop",0);
        if(basic==null)js("exitPlayer(true)");
    }

    void requestPrivate(String id) {
        if(!active || video!=null || resumeDialog!=null || pendingPlayback!=null || openingExternal
                || !bound || ExternalVideo.temporary(id) || !library.listed(id))return;
        if(playback==null) {
            pendingPlayback=()->requestPrivate(id);
            return;
        }
        library.cache.privateMode(true);
        gate.privateMode(true);
        privateVideo=true;
        playback.openPrivate(library,id);
    }

    private void requestBasicVideo(String id) {
        requestVideo(id,0,basic.playbackOrder(id),false);
    }
    private void requestVideo(String id,int saved,List<String> order,boolean resume) {
        requestVideo(id,saved,order,resume,false);
    }
    private void requestVideo(String id,int saved,List<String> order,boolean resume,boolean retry) {
        requestVideo(id,saved,order,resume,retry,false);
    }
    private void requestVideo(String id,int saved,List<String> order,boolean resume,boolean retry,boolean fromSavedList) {
        if(!active || video!=null || resumeDialog!=null || pendingPlayback!=null || openingExternal)return;
        VideoLibrary.Target item=library.target(id);
        if(!library.listed(id)) {reportError(new java.io.FileNotFoundException(),null,null);return;}
        if(!bound) {reportError(null,id,null);return;}
        if(playback==null) {
            pendingPlayback=()->requestVideo(id,saved,order,resume,retry,fromSavedList);
            return;
        }
        // Retrying a failed "start over" must not jump to the old resume point.
        int offset=!retry && options.contains("position:"+id)?PlaybackHistory.position(options,id):saved;
        Publication snapshot=published;
        JSONObject row=snapshot==null?null:snapshot.entries.get(id);
        int start=PlaybackHistory.resumePoint(offset,row==null?0:row.optDouble("duration",0));
        if(start<1000 || resume || options.getBoolean("autoResume",false)) {
            playback.open(library,order,id,Math.max(0,start),fromSavedList);
            return;
        }
        resumeDialog=new AlertDialog.Builder(this,dark?android.R.style.Theme_Material_Dialog_Alert:
                android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle("이어서 재생할까요?")
                .setMessage(item.name+"\n"+DateUtils.formatElapsedTime(start/1000)+"에서 멈췄습니다.")
                .setNeutralButton("취소",null)
                .setNegativeButton("처음부터",(d,i)->playback.open(library,order,id,0,fromSavedList))
                .setPositiveButton("이어보기",(d,i)->playback.open(library,order,id,start,fromSavedList))
                .setOnDismissListener(d->resumeDialog=null).show();
    }

    private void showVideo(VideoLibrary.Target item,int start) {
        String id=playback.id();
        if(video!=null)releaseSurface();
        else previousOrientation=getRequestedOrientation();
        privateVideo=playback.privatePlayback();
        library.cache.privateMode(privateVideo);
        gate.privateMode(privateVideo);
        videoId=id;
        lastDisplay=lastOptions=null;
        video=new VideoSurface(this,options.getInt("aspect:"+id,VideoGeometry.FIT),this::displayChanged);
        video.pictureInPicture(isInPictureInPictureMode());
        systemBars();
        root.addView(video,0,new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));
        if(basic!=null) {
            basic.setVisibility(View.GONE);
            if(controller==null) {
                controller=new BasicPlayer(this);
                root.addView(controller);
                layoutWindow();
            }
            controller.track(item.name);
        } else {
            String setup=ExternalVideo.temporary(id) && library.external!=null
                    ?"nativeExternal("+library.external.row()+");":"";
            js(setup+"nativeTrack("+JSONObject.quote(id)+","+start+","+playback.muted()+","+privateVideo+")");
        }
        updatePlaybackOptions();
        displayChanged();
        if(visible)video.attach(playback.output());
        captions=new CaptionSession(this,playback,id,options,subtitles);
        capture=new SceneCapture(this,playback,video,captions);
        root.addView(captions.view,1,new FrameLayout.LayoutParams(-1,-1));
        if(!privateVideo) {
            scene=new SeekPreview(this,item.playbackUri,frames);
            root.addView(scene,new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER));
        }
        nextBatteryCheck=0;
        captions.autoLoad(item);
        if(controller!=null)controller.captionInset();
        else js("captionInset()");
        ui.removeCallbacks(clock);
        clock.run();
    }

    private void updatePlaybackOptions() {
        boolean prev=playback.canMove(-1),next=playback.canMove(1);
        boolean highlight=playback.mode()>=PlaybackQueue.ONE || playback.pointA()>=0 || playback.sleepRemaining()>0;
        String state=prev+","+next+","+playback.speed()+","+highlight;
        if(state.equals(lastOptions))return;
        lastOptions=state;
        if(controller!=null)controller.options(prev,next,highlight);
        else js("nativeOptions("+JSONObject.quote(videoId)+","+state+")");
    }

    private final Runnable clock=new Runnable() {
        @Override public void run(){
            if(video==null || !visible)return;
            sync();
            ui.postDelayed(this,400);
        }
    };
    private void batteryStatus() {
        long now=SystemClock.elapsedRealtime();
        if(now<nextBatteryCheck)return;
        nextBatteryCheck=now+15000;
        BatteryManager manager=getSystemService(BatteryManager.class);
        int charge=manager==null?-1:manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        if(charge<0 || charge>100)charge=-1;
        if(controller!=null)controller.battery(charge);
        else js("batteryChanged("+JSONObject.quote(videoId)+","+charge+")");
    }
    private void sync() {
        if(video==null || playback==null || !playback.ready())return;
        updatePlaybackOptions();
        boolean playing=playback.playing(),ended=playback.ended();
        int length=playback.duration(),now=playing?playback.position():playback.framePosition();
        if(visible) {
            batteryStatus();
            VideoSize size=playback.output().getVideoSize();
            video.size(Math.round(size.width*size.pixelWidthHeightRatio),size.height);
        }
        video.setKeepScreenOn(playing && visible);
        updateAutomaticPip(playing && !choosingCaption && !picking);
        if(controller!=null) {
            controller.sync(playing,ended?length:now,length);
        } else js("tick("+now/1000d+","+length/1000d+","+!playing+","+ended+","+JSONObject.quote(videoId)+")");
    }
    private void releaseSurface() {
        ui.removeCallbacks(clock);
        if(video==null)return;
        updateAutomaticPip(false);
        if(capture!=null) {
            capture.close();
            capture=null;
        }
        if(scene!=null) {
            scene.dismiss();
            root.removeView(scene);
            scene=null;
        }
        if(playbackMenu!=null) {
            playbackMenu.dismiss();
            playbackMenu=null;
        }
        if(captions!=null) {
            captionPickerTarget=null;
            captions.close();
            root.removeView(captions.view);
            captions=null;
        }
        choosingCaption=resumeAfterPicker=false;
        video.attach(null);
        root.removeView(video);
        video=null;
        videoId=null;
    }
    void command(String action,double value) {
        if(action.equals("stop")) {
            if(levels!=null) {
                levels.applyBrightness(false);
                levels=null;
            }
            touchLocked=false;
            releaseSurface();
            if(playback!=null)playback.release();
            if(privateVideo) {
                privateVideo=false;
                library.cache.privateMode(false);
                gate.privateMode(false);
            }
            boolean external=library.external!=null;
            library.external=null;
            if(external && published==null && active && !openingExternal)scan(null);
            if(controller!=null) {root.removeView(controller);controller=null;}
            setFullscreen(false);
            if(rotationLocked) {
                rotationLocked=false;
                updateOrientation();
            }
            enteringPip=false;
            if(basic!=null) {
                if(historyDirty)basic.historyChanged();
                historyDirty=false;
                basic.setVisibility(View.VISIBLE);
            }
            if(browser!=null)browser.setVisibility(View.VISIBLE);
            if(dirty && active)ui.post(refreshChanges);
            systemBars();
            return;
        }
        if(video==null)return;
        if(action.equals("touchLock")) {setTouchLocked(value!=0);return;}
        if(action.equals("boost")) {
            if(!holdSpeed(value!=0) && value!=0)js("cancelGesture()");
            return;
        }
        if(touchLocked && !action.equals("pause"))return;
        if(action.equals("captions")) {
            if(captions!=null && active)captions.open();
            return;
        }
        if(action.equals("fullscreen")) {setFullscreen(value!=0);return;}
        if(action.equals("rotation")) {
            rotationLocked=value!=0;
            updateOrientation();
            displayChanged();
            return;
        }
        if(action.equals("aspect")) {
            int mode=(int)value;
            if(mode<0 || mode>=VideoGeometry.COUNT)return;
            video.select(mode);
            if(privateVideo || ExternalVideo.temporary(videoId))return;
            String key="aspect:"+videoId;
            if(mode==VideoGeometry.FIT)options.edit().remove(key).apply();
            else options.edit().putInt(key,mode).apply();
            return;
        }
        if(action.equals("resetZoom")) {video.select(video.frame.mode);return;}
        if(action.equals("pip")) {enterPip(false);return;}
        if(playback==null)return;
        if(action.equals("pause")) {playback.pause();return;}
        if(action.equals("mute")) {playback.mute(value!=0);return;}
        if(action.equals("move")) {playback.move((int)value);return;}
        if(action.equals("options")) {
            if(!playback.ready()) {
                Toast.makeText(this,"동영상을 준비하고 있습니다",Toast.LENGTH_SHORT).show();
            } else if(active && playbackMenu==null) {
                PlaybackMenu menu=new PlaybackMenu(this,playback,options);
                playbackMenu=menu;
                menu.show(()->{
                    if(playbackMenu==menu) {
                        playbackMenu=null;
                        updatePlaybackOptions();
                        showOverlay(true);
                    }
                });
            }
            return;
        }
        if(!playback.ready())return;
        try {
            switch(action) {
                case "frame":
                    if(canCapture() && !playback.playing() && (value==1 || value==-1))playback.stepFrame((int)value);
                    break;
                case "capture": if(capture!=null)capture.save();break;
                case "info": if(capture!=null)capture.info();break;
                case "resume": playback.play();break;
                case "seek": playback.seek((int)value);break;
                case "speed": playback.setSpeed((float)value);break;
            }
        } catch(IllegalArgumentException | IllegalStateException e){js("toast('이 파일에서는 지원하지 않는 기능입니다')");}
    }

    private boolean supportsPip() {
        return getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE);
    }
    private boolean allowedPip() {
        if(privateVideo || PrivacyGate.enabled(this) || !supportsPip())return false;
        try {
            android.app.AppOpsManager ops=getSystemService(android.app.AppOpsManager.class);
            int mode=ops.checkOpNoThrow(android.app.AppOpsManager.OPSTR_PICTURE_IN_PICTURE,
                    android.os.Process.myUid(),getPackageName());
            return mode==android.app.AppOpsManager.MODE_ALLOWED || mode==android.app.AppOpsManager.MODE_DEFAULT;
        } catch(RuntimeException denied) {return false;}
    }

    private PictureInPictureParams pipParams(boolean automatic) {
        Rect bounds=new Rect();
        PictureInPictureParams.Builder params=new PictureInPictureParams.Builder();
        if(Build.VERSION.SDK_INT>=31)params.setAutoEnterEnabled(automatic);
        if(video.getGlobalVisibleRect(bounds) && bounds.height()>0) {
            // Keep portrait and ultrawide videos within the platform's legal aspect range.
            int ratio=Math.round(1000f*video.getWidth()/Math.max(1,video.getHeight()));
            params.setAspectRatio(new Rational(Math.max(420,Math.min(2380,ratio)),1000));
            params.setSourceRectHint(bounds);
        }
        return params.build();
    }

    // The existing player stays attached throughout PiP. If the platform refuses,
    // the normal lifecycle chooses background audio or pause for that same player.
    private void updateAutomaticPip(boolean playing) {
        if(Build.VERSION.SDK_INT<31 || video==null)return;
        boolean enabled=playing && !privateVideo && !PrivacyGate.enabled(this) && pipPermitted && Controls.autoPip(options);
        if(!enabled && !autoPipArmed)return;
        int width=video.getWidth(),height=video.getHeight();
        if(enabled==autoPipArmed && width==pipWidth && height==pipHeight)return;
        if(!supportsPip())return;
        try {
            setPictureInPictureParams(pipParams(enabled));
            autoPipArmed=enabled;
            pipWidth=width;pipHeight=height;
        } catch(IllegalStateException | IllegalArgumentException | SecurityException unsupported) {
            autoPipArmed=false;
        }
    }

    @Override protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if(Build.VERSION.SDK_INT<31 && Controls.autoPip(options) && !picking && !choosingCaption
                && active && !isFinishing() && video!=null && playback!=null && playback.playing() && allowedPip())
            enterPip(true);
    }

    private void enterPip(boolean automatic) {
        if(enteringPip || isInPictureInPictureMode())return;
        if(privateVideo || PrivacyGate.enabled(this)) {
            if(!automatic)Toast.makeText(this,"개인정보 보호 중에는 화면 속 화면을 사용할 수 없습니다.",Toast.LENGTH_SHORT).show();
            return;
        }
        if(!supportsPip()) {
            if(!automatic)Toast.makeText(this,"이 기기에서는 화면 속 화면을 지원하지 않습니다",Toast.LENGTH_SHORT).show();
            return;
        }
        if(video==null || playback==null || !playback.ready() || !active) {
            if(!automatic)Toast.makeText(this,"동영상이 준비되면 다시 시도해 주세요",Toast.LENGTH_SHORT).show();
            return;
        }
        enteringPip=true;
        cancelInput();
        video.pictureInPicture(true);
        showOverlay(false);
        try {
            if(enterPictureInPictureMode(pipParams(autoPipArmed)))return;
        } catch(IllegalStateException | IllegalArgumentException | SecurityException ignored) {
            // Device policy, app access or the current window mode can prevent PiP.
        }
        enteringPip=false;
        video.pictureInPicture(false);
        showOverlay(true);
        if(!automatic)Toast.makeText(this,"화면 속 화면을 열 수 없습니다. 앱의 화면 속 화면 권한을 확인하세요.",Toast.LENGTH_LONG).show();
    }

    private void showOverlay(boolean show) {
        View overlay=controller!=null?controller:browser;
        if(overlay==null || video==null)return;
        overlay.setVisibility(show?View.VISIBLE:View.INVISIBLE);
        if(show) {
            if(controller!=null)controller.reveal();
            else js("if(current)reveal()");
        }
    }

    @Override public void onPictureInPictureModeChanged(boolean pip,Configuration config) {
        super.onPictureInPictureModeChanged(pip,config);
        enteringPip=false;
        if(video!=null)video.pictureInPicture(pip);
        showOverlay(!pip);
        if(!pip)showPendingError();
        if(captions!=null)captions.style();
        if(pip)captionInset(0);
    }

    @Override public void onBackPressed(){
        if(!active || PrivacyGate.locked(this)){moveTaskToBack(true);return;}
        if(video!=null && touchLocked)setTouchLocked(false);
        else if(video!=null && fullscreen)setFullscreen(false);
        else if(basic!=null && video!=null)command("stop",0);
        else if(basic!=null && basic.back())return;
        else if(ready && browser!=null)js("back()");
        else finish();
    }
    @Override protected void onStart(){
        super.onStart();
        posture.start();
        visible=true;
    }
    private boolean audioInBackground() {
        return playback!=null && playback.backgroundActive() && !isFinishing() && !isInPictureInPictureMode();
    }
    private boolean interrupted() {
        return playback!=null && playback.interrupted();
    }
    @Override protected void onPause(){
        active=false;scannedOnResume=false;
        if(capture!=null)capture.hide();
        ui.removeCallbacks(retention);
        gate.pause();
        if(privateVideo && !choosingCaption)closePlayer();
        cancelInput();
        if(levels!=null)levels.applyBrightness(false);
        if(video!=null && !enteringPip && !isInPictureInPictureMode() && !autoPipArmed
                && !audioInBackground() && !interrupted() && !isInMultiWindowMode())command("pause",0);
        super.onPause();
    }
    @Override protected void onResume(){
        super.onResume();
        gate.resume();
    }

    void resumeContent() {
        if(active || isDestroyed() || isFinishing())return;
        active=true;
        pruneHistory();
        if(browser==null && basic==null)buildContent();
        systemBars();
        if(incoming!=null) {
            Intent launch=incoming;
            incoming=null;
            receiveIntent(launch);
        }
        while(active && !waiting.isEmpty())waiting.remove().run();
        pipPermitted=Build.VERSION.SDK_INT>=31 && allowedPip();
        if(video!=null && playback!=null) {
            video.attach(playback.output());
            ui.removeCallbacks(clock);
            clock.run();
        }
        startPendingPlayback();
        showPendingError();
        if(video!=null && playback!=null)playback.resumeIfFocused();
        // A quick return can coalesce the PiP callbacks. Restore controls from
        // the current window state even if the mode-change callback was skipped.
        if(video!=null && !isInPictureInPictureMode()) {
            if(resumeAfterPicker && !choosingCaption) {
                resumeAfterPicker=false;
                command("resume",0);
            }
            if(levels!=null)levels.applyBrightness(true);
            enteringPip=false;
            video.pictureInPicture(false);
            showOverlay(true);
        }
        picking=false;
        if(video!=null && playback!=null)updateAutomaticPip(playback.playing() && !choosingCaption);
        loadLibrary();
    }
    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if(library!=null && !images.isShutdown())images.execute(()->{
            library.cache.trimMemory();
            BookmarkCache.trim(getApplicationContext());
        });
    }
    @Override protected void onStop(){
        visible=false;
        posture.stop();
        ui.removeCallbacks(clock);
        if(video!=null) {
            boolean retain=isInMultiWindowMode() || isChangingConfigurations();
            if(retain && !audioInBackground() && !interrupted())command("pause",0);
            if(retain || choosingCaption || audioInBackground() || interrupted()) {
                sync();
                video.attach(null);
            } else closePlayer();
        }
        super.onStop();
    }
    @Override protected void onDestroy(){
        gate.destroy();
        if(pendingScene!=null)pendingScene.recycle();
        waiting.clear();
        if(resumeDialog!=null)resumeDialog.dismiss();
        if(savedLists!=null)savedLists.dismiss();
        viewRevision++;
        externalResult=null;
        pendingError=null;
        pendingPlayback=null;
        if(playback!=null)playback.observe(null);
        if(audioInBackground())releaseSurface();
        else command("stop",0);
        if(bound)unbindService(connection);
        generation++;
        if(watching)getContentResolver().unregisterContentObserver(changes);
        files.destroy();
        worker.shutdownNow();
        // Let a user-confirmed PNG finish publishing even if the Activity is closed.
        if(savingScene)images.shutdown();
        else images.shutdownNow();
        subtitles.shutdownNow();
        frames.shutdown();
        ui.removeCallbacksAndMessages(null);
        if(browser!=null){root.removeView(browser);browser.destroy();}
        super.onDestroy();
    }
}
