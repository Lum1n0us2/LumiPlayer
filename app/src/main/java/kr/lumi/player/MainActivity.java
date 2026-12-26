package kr.lumi.player;

import android.Manifest;
import android.app.Activity;
import android.app.PictureInPictureParams;
import android.graphics.Rect;
import android.util.Rational;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.widget.Toast;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.graphics.Color;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.VideoView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int ACCESS=10, OPEN=11, LINK_FOLDER=12;
    private static final String ORIGIN="https://app.lumi.invalid/";
    private static final String READ=Build.VERSION.SDK_INT>=33
            ? Manifest.permission.READ_MEDIA_VIDEO : Manifest.permission.READ_EXTERNAL_STORAGE;
    private static final String LIMITED=Build.VERSION.SDK_INT>=34
            ? Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED : "";
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private WebView browser;
    private BasicLibrary basic;
    private BasicPlayer controller;
    private String videoId;
    private int pendingSeek=-1;
    private boolean enteringPip,muted;
    private float speed=1f;
    private FrameLayout root;
    private VideoLibrary library;
    private SharedPreferences options;
    private FileActions files;
    private VideoView video;
    private MediaPlayer media;
    private boolean ready, active, dark, fullscreen, ended;
    private volatile int generation;
    private boolean watching, dirty, picking, requesting, includeRates;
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
    private boolean scannedOnResume;

    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        options=getSharedPreferences("basicLibrary",0);
        library=new VideoLibrary(getApplicationContext());
        files=new FileActions(this,library,worker,deleted->{
            if(deleted!=null) {
                if(basic!=null)basic.discardDeleted(deleted);
                else js("discardDeleted("+JSONObject.quote(deleted)+")");
            }
            scan(null);
        });
        root=new FrameLayout(this);
        setContentView(root);
        if(Build.VERSION.SDK_INT>=35) {
            root.setOnApplyWindowInsetsListener((view,insets)->{
                android.graphics.Insets safe=insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                view.setPadding(safe.left,safe.top,safe.right,safe.bottom);
                return WindowInsets.CONSUMED;
            });
        }
        systemBars();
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

    private void useBasicLibrary() {
        if(video!=null)command("stop",0);
        if(browser!=null) {
            root.removeView(browser);
            browser.destroy();
            browser=null;
        }
        applyNativeTheme();
        basic=new BasicLibrary(this,library,worker,files,()->scan(null),this::pickFile,this::requestAccess,
                id->startVideo(id,0),enabled->{
                    includeRates=enabled;
                    if(enabled)scan(null);
                });
        includeRates=basic.needsRates();
        root.addView(basic);
        ready=true;
        if(active)loadLibrary();
    }

    private final class LocalAssets extends WebViewClient {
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
                        byte[] data=library.thumbnail(path.substring(6),"1".equals(u.getQueryParameter("large")));
                        if(data!=null) return new WebResourceResponse("image/jpeg",null,new ByteArrayInputStream(data));
                    }
                    if(path.matches("index\\.html|mark\\.svg|style\\.css|(library|icons|player|view-options|management)\\.js")) {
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
        if(!active || !ready || requesting || picking || files.busy() || video!=null)return;
        if(!allowed(READ) && !hasLimitedAccess() && !getPreferences(0).getBoolean("asked",false)) {
            requestAccess();
            return;
        }
        if(!scannedOnResume)scan(null);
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
    private void scan(Uri picked) {
        scannedOnResume=true;
        dirty=false;
        ui.removeCallbacks(refreshChanges);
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
        final ListFilter filter=new ListFilter(options.getBoolean("nomedia",true),options.getBoolean("showHidden",false));
        final String access=allowed(READ)?"full":hasLimitedAccess()?"limited":"denied";
        worker.execute(()->{
            try {
                if(revision!=generation && picked==null)return;
                JSONArray rows=library.scan(!access.equals("denied"),picked,filter,
                        ()->generation!=revision || Thread.currentThread().isInterrupted());
                String id=library.getSelectedId();
                if(revision!=generation || isDestroyed())return;
                if(rates && library.hasMissingRates(rows)) {
                    publishRows(rows,access,revision,null);
                    rows=library.withFrameRates(rows,()->generation!=revision || Thread.currentThread().isInterrupted());
                }
                publishRows(rows,access,revision,picked!=null?id:null);
                if(picked!=null && id==null)ui.post(()->{
                    if(revision==generation && !isDestroyed())failure();
                });
            } catch(Exception error) {
                ui.post(()->{
                    if(revision!=generation || isDestroyed())return;
                    if(basic!=null)basic.show(new JSONArray(),"error");
                    else js("libraryLoaded([],'error')");
                });
            }
        });
    }

    private void publishRows(JSONArray rows,String access,int revision,String playId) {
        if(revision!=generation || isDestroyed())return;
        String data=rows.toString();
        ui.post(()->{
            if(revision!=generation || isDestroyed())return;
            if(basic!=null) {
                basic.show(rows,access);
                if(playId!=null)startVideo(playId,0);
            } else {
                String code="libraryLoaded("+data+",'"+access+"')";
                if(playId!=null)code+=";navigate(1);playVideo(byId("+JSONObject.quote(playId)+"))";
                js(code);
            }
        });
    }
    private void pickFile() {
        Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("video/*")
                .addCategory(Intent.CATEGORY_OPENABLE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try { picking=true; startActivityForResult(intent,OPEN); }
        catch(ActivityNotFoundException e) {picking=false;js("toast('파일 선택기를 열 수 없습니다')");}
    }
    void linkFolder() {
        if(picking || files.busy() || !active)return;
        Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .putExtra(Intent.EXTRA_LOCAL_ONLY,true)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {picking=true;startActivityForResult(intent,LINK_FOLDER);}
        catch(ActivityNotFoundException e) {
            picking=false;
            Toast.makeText(this,"폴더 선택기를 열 수 없습니다",Toast.LENGTH_SHORT).show();
        }
    }
    void unlinkFolder(String key) {
        library.linked.unlink(key);
        refreshLinks();
    }
    private void refreshLinks() {
        if(basic!=null)basic.refreshLinks();
        else js("refreshSettings()");
        scan(null);
    }

    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if(request==LINK_FOLDER) {
            if(result==RESULT_OK && data!=null && data.getData()!=null) {
                boolean added=library.linked.link(data.getData());
                Toast.makeText(this,added?"폴더를 연결했습니다":"기기 저장소의 하위 폴더를 선택해 주세요",Toast.LENGTH_SHORT).show();
                if(added)refreshLinks();
            }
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
        files.permissionResult(request,results);
        if(request==ACCESS) {
            requesting=false;
            if(ready)scan(null);
        }
    }

    private final class Bridge {
        @JavascriptInterface public void initialize(boolean rates) {
            ui.post(()->{includeRates=rates;ready=true;loadLibrary();});
        }
        @JavascriptInterface public void refresh(){ui.post(()->scan(null));}
        @JavascriptInterface public void frameRates(boolean enabled) {
            ui.post(()->{
                boolean changed=includeRates!=enabled;
                includeRates=enabled;
                if(changed && enabled) scan(null);
            });
        }
        @JavascriptInterface public void edit(boolean folder,String key,boolean delete) {
            ui.post(()->{if(video==null && active)files.edit(folder,key,delete);});
        }
        @JavascriptInterface public String readSettings() {
            JSONObject data=new JSONObject();
            try {
                // Preserve the existing WebView theme until it has been shared with the fallback UI.
                if(options.contains("theme"))data.put("theme",options.getInt("theme",0));
                data.put("nomedia",options.getBoolean("nomedia",true));
                data.put("showHidden",options.getBoolean("showHidden",false));
            } catch(org.json.JSONException e) {throw new IllegalStateException(e);}
            return data.toString();
        }
        @JavascriptInterface public void saveSettings(int theme,boolean nomedia,boolean hidden) {
            if(theme<0 || theme>2)return;
            boolean changed=nomedia!=options.getBoolean("nomedia",true) || hidden!=options.getBoolean("showHidden",false);
            options.edit().putInt("theme",theme).putBoolean("nomedia",nomedia).putBoolean("showHidden",hidden).apply();
            if(changed)ui.post(()->scan(null));
        }
        @JavascriptInterface public String linkedFolders() {return library.linked.links().toString();}
        @JavascriptInterface public void linkFolder() {ui.post(MainActivity.this::linkFolder);}
        @JavascriptInterface public void unlinkFolder(String key) {ui.post(()->MainActivity.this.unlinkFolder(key));}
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
        @JavascriptInterface public void theme(boolean value){ui.post(()->{dark=value;systemBars();});}
        @JavascriptInterface public void play(String id,int position){ui.post(()->startVideo(id,position));}
        @JavascriptInterface public void control(String action,double value){ui.post(()->command(action,value));}
        @JavascriptInterface public void finishApp(){ui.post(MainActivity.this::finish);}
    }

    boolean applyNativeTheme() {
        int theme=options.getInt("theme",0);
        boolean systemDark=(getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)==Configuration.UI_MODE_NIGHT_YES;
        dark=theme==2 || (theme==0 && systemDark);
        systemBars();
        return dark;
    }

    @Override public void onConfigurationChanged(Configuration next) {
        super.onConfigurationChanged(next);
        if(basic!=null)basic.applyTheme();
    }

    private void systemBars() {
        boolean night=dark || video!=null;
        int color=night?Color.rgb(25,26,28):Color.WHITE;
        root.setBackgroundColor(color);
        getWindow().setStatusBarColor(color);
        getWindow().setNavigationBarColor(color);
        int flags=night?0:View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        if(fullscreen) flags|=View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                |View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
        getWindow().getDecorView().setSystemUiVisibility(flags);
    }

    private void failure() {
        if(basic==null)js("playbackError()");
        else {
            command("stop",0);
            android.widget.Toast.makeText(this,"동영상을 열 수 없습니다",android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    void startVideo(String id,int start) {
        VideoLibrary.Target item=library.target(id);
        if(item==null || item.uri==null) {failure();return;}
        if(video!=null)releaseSurface();
        VideoView surface=new VideoView(this);
        video=surface;
        videoId=id;
        ended=false;
        systemBars();
        root.addView(surface,0,new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));
        if(basic!=null) {
            basic.setVisibility(View.GONE);
            if(controller==null) {
                controller=new BasicPlayer(this,basic.playbackOrder(id));
                root.addView(controller);
            }
            controller.track(id,item.name);
        }
        int resume=basic!=null?options.getInt("position:"+id,0):start;
        surface.setOnPreparedListener(mp->{
            if(surface!=video)return;
            media=mp;
            mp.setOnSeekCompleteListener(player->{
                if(surface!=video || player!=media)return;
                pendingSeek=-1;
                sync();
            });
            if(muted)mp.setVolume(0,0);
            if(resume>0 && resume<mp.getDuration())seek(resume);
            if(active || isInPictureInPictureMode()) {
                surface.start();
                if(speed!=1f)command("speed",speed);
            }
            if(basic!=null)basic.markPlayed(id,false);
            ui.removeCallbacks(clock);
            clock.run();
        });
        surface.setOnCompletionListener(mp->{
            if(surface!=video)return;
            ended=true;
            pendingSeek=-1;
            if(basic!=null)basic.markPlayed(id,true);
            sync();
        });
        surface.setOnErrorListener((mp,what,extra)->{
            if(surface==video)failure();
            return true;
        });
        try {surface.setVideoURI(item.uri);}
        catch(RuntimeException e){failure();}
    }

    private final Runnable clock=new Runnable() {
        @Override public void run(){
            if(video==null)return;
            sync();
            ui.postDelayed(this,400);
        }
    };
    private int position() {
        return pendingSeek>=0?pendingSeek:Math.max(0,video.getCurrentPosition());
    }
    private void sync() {
        if(video==null || media==null)return;
        boolean playing=video.isPlaying();
        int length=video.getDuration(),now=position();
        if(playing)getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if(controller!=null)controller.sync(playing,ended?length:now,length);
        else js("tick("+now/1000d+","+length/1000d+","+!playing+","+ended+","+JSONObject.quote(videoId)+")");
    }
    private void releaseSurface() {
        ui.removeCallbacks(clock);
        if(basic!=null && media!=null) {
            options.edit().putInt("position:"+videoId,ended?0:position()).apply();
        }
        VideoView surface=video;
        video=null;
        media=null;
        videoId=null;
        pendingSeek=-1;
        surface.stopPlayback();
        root.removeView(surface);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }
    private void seek(int target) {
        int bounded=Math.max(0,Math.min(target,video.getDuration()));
        media.seekTo(bounded,MediaPlayer.SEEK_CLOSEST);
        // Keep the new time on screen while the decoder finishes the seek.
        pendingSeek=bounded;
        ended=false;
    }
    void command(String action,double value) {
        if(video==null)return;
        if(action.equals("stop")) {
            releaseSurface();
            if(controller!=null) {root.removeView(controller);controller=null;}
            fullscreen=muted=enteringPip=false;
            speed=1f;
            if(basic!=null)basic.setVisibility(View.VISIBLE);
            if(browser!=null)browser.setVisibility(View.VISIBLE);
            if(dirty && active)ui.post(refreshChanges);
            systemBars();
            return;
        }
        if(action.equals("fullscreen")) {
            fullscreen=value!=0;systemBars();return;
        }
        if(action.equals("pip")) {enterPip();return;}
        if(media==null)return;
        try {
            switch(action) {
                case "pause": video.pause(); break;
                case "resume":
                    if(ended)seek(0);
                    video.start();break;
                case "seek": seek((int)value);break;
                case "mute":
                    muted=value!=0;
                    float level=muted?0:1;
                    media.setVolume(level,level);break;
                case "speed":
                    boolean paused=!video.isPlaying();
                    media.setPlaybackParams(media.getPlaybackParams().setSpeed((float)value));
                    speed=(float)value;
                    if(paused)video.pause();
                    break;
            }
            sync();
        } catch(IllegalArgumentException | IllegalStateException e){js("toast('이 파일에서는 지원하지 않는 기능입니다')");}
    }

    private void enterPip() {
        if(enteringPip || isInPictureInPictureMode())return;
        if(!getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
            Toast.makeText(this,"이 기기에서는 화면 속 화면을 지원하지 않습니다",Toast.LENGTH_SHORT).show();
            return;
        }
        if(media==null || !active) {
            Toast.makeText(this,"동영상이 준비되면 다시 시도해 주세요",Toast.LENGTH_SHORT).show();
            return;
        }
        Rect bounds=new Rect();
        PictureInPictureParams.Builder params=new PictureInPictureParams.Builder();
        // Only the PiP button should keep playback running when leaving the app.
        if(Build.VERSION.SDK_INT>=31)params.setAutoEnterEnabled(false);
        if(video.getGlobalVisibleRect(bounds) && bounds.height()>0) {
            // Keep portrait and ultrawide videos within the platform's legal aspect range.
            int ratio=Math.round(1000f*bounds.width()/bounds.height());
            params.setAspectRatio(new Rational(Math.max(420,Math.min(2380,ratio)),1000));
            params.setSourceRectHint(bounds);
        }
        enteringPip=true;
        showOverlay(false);
        try {
            if(enterPictureInPictureMode(params.build()))return;
        } catch(IllegalStateException | IllegalArgumentException | SecurityException ignored) {
            // Device policy, app access or the current window mode can prevent PiP.
        }
        enteringPip=false;
        showOverlay(true);
        Toast.makeText(this,"화면 속 화면을 열 수 없습니다. 앱의 화면 속 화면 권한을 확인하세요.",Toast.LENGTH_LONG).show();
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
        showOverlay(!pip);
    }

    @Override public void onBackPressed(){
        if(basic!=null && video!=null)command("stop",0);
        else if(basic!=null && basic.back())return;
        else if(ready && browser!=null)js("back()");
        else finish();
    }
    @Override protected void onPause(){
        active=false;scannedOnResume=false;
        if(video!=null && !enteringPip && !isInPictureInPictureMode() && video.isPlaying()) command("pause",0);
        super.onPause();
    }
    @Override protected void onResume(){
        super.onResume();active=true;systemBars();
        // A quick return can coalesce the PiP callbacks. Restore controls from
        // the current window state even if the mode-change callback was skipped.
        if(video!=null && !isInPictureInPictureMode()) {
            enteringPip=false;
            showOverlay(true);
        }
        loadLibrary();
        picking=false;
    }
    @Override protected void onStop(){
        // A detached VideoView releases its MediaPlayer. Preserve the resume point
        // instead of retaining a stale instance or playing in the background.
        if(video!=null) {
            command("stop",0);
            js("exitPlayer()");
        }
        super.onStop();
    }
    @Override protected void onDestroy(){
        command("stop",0);
        generation++;
        if(watching)getContentResolver().unregisterContentObserver(changes);
        worker.shutdownNow();
        ui.removeCallbacksAndMessages(null);
        if(browser!=null){root.removeView(browser);browser.destroy();}
        super.onDestroy();
    }
}
