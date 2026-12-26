package kr.lumi.player;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final String ORIGIN="https://app.lumi.invalid/";
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService images=Executors.newFixedThreadPool(2);
    private WebView browser;
    private volatile BasicLibrary basic;
    private FrameLayout root;
    private WindowPosture posture;
    private final Rect cutout=new Rect();
    private String lastEnvironment;
    private boolean oled;
    private VideoLibrary library;
    private SharedPreferences options;
    private boolean ready,active,dark;
    private MediaAccess permissions;
    private LibraryController catalog;
    private FileCoordinator files;
    private PlaybackScreen player;
    private PrivacyGate gate;
    private final java.util.ArrayDeque<Runnable> waiting=new java.util.ArrayDeque<>();

    void whenActive(Runnable task) {
        if(isFinishing() || isDestroyed())return;
        if(active && !PrivacyGate.locked(this))task.run();
        else waiting.add(task);
    }

    boolean active() {return active;}
    boolean ready() {return ready;}
    boolean dark() {return dark;}
    WebView browser() {return browser;}
    BasicLibrary basic() {return basic;}
    PlaybackScreen player() {return player;}
    FileCoordinator files() {return files;}
    void privateMode(boolean value) {gate.privateMode(value);}
    void lockScheduleChanged() {player.scheduleLock();}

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
        options=Records.open(this);
        PlaybackHistory.upgrade(options);
        library=new VideoLibrary(getApplicationContext(),options);
        root=new FrameLayout(this);
        posture=new WindowPosture(this,this::layoutWindow);
        root.addOnLayoutChangeListener((v,l,t,r,b,oldL,oldT,oldR,oldB)->layoutWindow());
        gate=new PrivacyGate(this,options,root);
        permissions=new MediaAccess(this);
        catalog=new LibraryController(this,library,permissions,options,ui,worker,images);
        files=new FileCoordinator(this,library,catalog,permissions,options,ui,worker,images);
        player=new PlaybackScreen(this,root,library,catalog,files,options,ui);
        if(state==null)files.accept(getIntent());
        setContentView(root);
        player.bind();
        if(Build.VERSION.SDK_INT>=35) {
            root.setOnApplyWindowInsetsListener((view,insets)->{
                int types=WindowInsets.Type.displayCutout()|WindowInsets.Type.ime();
                if(!player.fullscreen())types|=WindowInsets.Type.systemBars();
                android.graphics.Insets safe=insets.getInsets(types);
                // On edge-to-edge devices a camera cutout should offset the
                // controls, without shifting the whole video to one side.
                if(player.fullscreen())view.setPadding(0,0,0,0);
                else view.setPadding(safe.left,safe.top,safe.right,safe.bottom);
                int side=player.fullscreen()?Math.max(safe.left,safe.right):0;
                cutout.set(side,player.fullscreen()?safe.top:0,side,player.fullscreen()?safe.bottom:0);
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
    void layoutWindow() {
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
        BasicPlayer controller=player.controller();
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

    JSONObject folderOptions() {return catalog.folderOptions();}
    void setFolderOptions(JSONObject data) {catalog.setFolderOptions(data);}
    void moveFolderSort(String from,String to) {catalog.moveFolderSort(from,to);}
    void thumbnailInfo(boolean clear) {catalog.thumbnailInfo(clear);}
    List<String> queueCandidates() {return catalog.queueCandidates();}
    boolean inLibrary(String id) {return catalog.inLibrary(id);}
    String videoTitle(String id) {return catalog.videoTitle(id);}
    void playlists(List<String> ids) {catalog.playlists(ids);}
    JSONArray backupRows() {return catalog.visibleRows();}

    void playSaved(String id,List<String> order,PlaybackHistory.Start policy) {player.playSaved(id,order,policy);}
    void requestPrivate(String id) {player.requestPrivate(id);}
    void captionInset(double fraction) {player.captionInset(fraction);}
    boolean canCapture() {return player.canCapture();}
    void captureBookmark(java.util.function.Consumer<Bitmap> done) {player.captureBookmark(done);}
    boolean canPan() {return player.canPan();}
    void adjustLevel(boolean volume,double distance,boolean first) {player.adjustLevel(volume,distance,first);}
    boolean holdSpeed(boolean enable) {return player.holdSpeed(enable);}
    void previewScene(int ms,int origin,boolean hold) {player.previewScene(ms,origin,hold);}
    void transform(View overlay,double factor,double x,double y,double nextX,double nextY) {
        player.transform(overlay,factor,x,y,nextX,nextY);
    }
    void command(String action,double value) {player.command(action,value);}
    void saveScene(Bitmap frame) {files.saveScene(frame);}
    void pickCaption(boolean remember) {files.pickCaption(remember);}

    JSONArray trialRows() {return catalog.visibleRows();}
    byte[] trialThumbnail(String id) {
        return library.listed(id)?library.thumbnail(id,library.version(id),false):null;
    }
    void playTrial(String id,List<String> order) {
        if(!active || player.busy() || PrivacyGate.locked(this) || !library.listed(id))return;
        if(browser!=null)js("if(!document.getElementById('settingsPage').hidden)closeSettings()");
        else if(basic!=null)basic.leaveTrialSettings();
        player.requestVideo(id,0,order,false);
    }
    void trialChanged() {
        if(basic!=null)basic.trialChanged();
        if(ready)js("trialChanged()");
    }

    private void useBasicLibrary() {
        if(player.showing())command("stop",0);
        if(browser!=null) {
            root.removeView(browser);
            browser.destroy();
            browser=null;
        }
        applyNativeTheme();
        basic=new BasicLibrary(this,library,images,files.actions,()->catalog.scan(null),files::pickFile,
                permissions::request,player::requestBasicVideo,catalog::requestRates);
        catalog.initialize(basic.needsRates());
        root.addView(basic);
        layoutWindow();
        ready=true;
        if(active)catalog.load();
    }

    final class LocalAssets extends WebViewClient {
        static final java.util.regex.Pattern UI_ASSET=java.util.regex.Pattern.compile(
                "index\\.html|mark\\.svg|(style|layout|recent|density|player-controls)\\.css|(layout|backup|library|icons|scene|player|video-display|view-options|management|playlists|windowed-list)\\.js");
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

    void js(String code) {
        if(!isDestroyed() && browser!=null) browser.evaluateJavascript(code,null);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        files.accept(intent);
    }
    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if(gate.result(request,result))return;
        whenActive(()->files.handleResult(request,result,data));
    }
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] results) {
        super.onRequestPermissionsResult(request,permissions,results);
        whenActive(()->files.permissionReceived(request,results));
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
                catalog.invalidate();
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
                case 4: case 5: files.backups.start(index==4,options.getString("pendingRestore","{}"));break;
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
            ui.post(()->{if(active && !player.showing())gate.update(key,value);});
        }
        @JavascriptInterface public String lastRestore() {return options.getString("lastRestore","");}
        @JavascriptInterface public void backup(boolean exporting,String web) {
            ui.post(()->{if(active && !files.busy() && !player.showing())files.backups.start(exporting,web);});
        }
        @JavascriptInterface public void initialize(boolean rates) {
            ui.post(()->{
                catalog.initialize(rates);
                ready=true;
                lastEnvironment=null;
                layoutWindow();
                pruneHistory();
                catalog.load();
            });
        }
        @JavascriptInterface public void thumbnails(boolean clear) {ui.post(()->thumbnailInfo(clear));}
        @JavascriptInterface public void refresh(){ui.post(()->catalog.scan(null));}
        @JavascriptInterface public void frameRates(boolean enabled,String path) {
            ui.post(()->catalog.requestRates(enabled,path));
        }
        @JavascriptInterface public void edit(boolean folder,String key,boolean delete) {
            ui.post(()->{if(!player.showing() && active)files.actions.edit(folder,key,delete);});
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
            ui.post(()->{if(active && !player.showing())files.actions.batch(action,ids,includesFolder);});
        }
        @JavascriptInterface public String syncFavorites(String data) {return Records.favorites(options,data);}
        @JavascriptInterface public void trial() {
            ui.post(()->{
                if(active && !player.busy() && !PrivacyGate.locked(MainActivity.this))TrialScreens.open(MainActivity.this);
            });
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
            if(changed)ui.post(()->catalog.scan(null));
        }
        @JavascriptInterface public void updateSettings(boolean clear) {
            BasicLibrary.updateOptions(options,clear);
            if(!clear)ui.post(()->catalog.scan(null));
        }
        @JavascriptInterface public int takeSettingsChanges() {
            int changes=options.getInt("webChanges",0);
            if(changes!=0)options.edit().remove("webChanges").apply();
            return changes;
        }
        @JavascriptInterface public void pick(){ui.post(files::pickFile);}
        @JavascriptInterface public void grant(){ui.post(permissions::request);}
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
            ui.post(()->player.requestVideo(id,position,ids,resume));
        }
        @JavascriptInterface public void control(String action,double value){ui.post(()->command(action,value));}
        @JavascriptInterface public void preview(String id,int ms,int origin,boolean hold) {
            ui.post(()->{if(player.current(id))previewScene(ms,origin,hold);});
        }
        @JavascriptInterface public void inset(String id,double fraction) {
            ui.post(()->{if(player.current(id))captionInset(fraction);});
        }
        @JavascriptInterface public void level(String id,boolean volume,double distance,boolean first) {
            ui.post(()->{
                if(player.current(id))adjustLevel(volume,distance,first);
            });
        }
        @JavascriptInterface public void transform(String id,double factor,double x,double y,double nextX,double nextY) {
            ui.post(()->{
                if(browser!=null && player.current(id))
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
        player.cancelInput();
        if(basic!=null)basic.applyTheme();
        else systemBars();
    }

    void systemBars() {
        boolean night=dark || player.showing();
        boolean immersive=player.fullscreen() && !isInPictureInPictureMode();
        int color=oled?Color.BLACK:player.showing()?Color.rgb(13,15,19):night?Color.rgb(25,26,28):Color.WHITE;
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
    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if(player==null)return;
        if(!focused)player.cancelInput();
        if(focused && player.fullscreen())systemBars();
    }

    @Override protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        player.onUserLeaveHint();
    }
    @Override public void onPictureInPictureModeChanged(boolean pip,Configuration config) {
        super.onPictureInPictureModeChanged(pip,config);
        player.pictureInPictureChanged(pip);
    }
    @Override public void onBackPressed() {
        if(!active || PrivacyGate.locked(this)){moveTaskToBack(true);return;}
        if(player.back())return;
        if(basic!=null && basic.back())return;
        if(ready && browser!=null)js("back()");
        else finish();
    }
    @Override protected void onStart() {
        super.onStart();
        posture.start();
        player.start();
    }
    @Override protected void onPause() {
        active=false;
        catalog.pause();
        files.backups.pause();
        TrialScreens.dismiss(this);
        ui.removeCallbacks(retention);
        gate.pause();
        player.pause();
        super.onPause();
    }
    @Override protected void onResume() {
        super.onResume();
        gate.resume();
    }

    void resumeContent() {
        if(active || isDestroyed() || isFinishing())return;
        active=true;
        pruneHistory();
        if(browser==null && basic==null)buildContent();
        systemBars();
        files.resume();
        while(active && !waiting.isEmpty())waiting.remove().run();
        player.resume();
        catalog.load();
    }
    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if(library!=null && !images.isShutdown())images.execute(()->{
            library.cache.trimMemory();
            BookmarkCache.trim(getApplicationContext());
        });
    }
    @Override protected void onStop() {
        player.stop();
        posture.stop();
        super.onStop();
    }
    @Override protected void onDestroy() {
        gate.destroy();
        waiting.clear();
        player.destroy();
        catalog.destroy();
        files.destroy();
        worker.shutdownNow();
        // Finish publishing user-confirmed captures after the Activity closes.
        if(files.savingScene())images.shutdown();
        else images.shutdownNow();
        ui.removeCallbacksAndMessages(null);
        if(browser!=null){root.removeView(browser);browser.destroy();}
        super.onDestroy();
    }
}
