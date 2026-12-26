package kr.lumi.player;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PictureInPictureParams;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.SystemClock;
import android.text.format.DateUtils;
import android.util.Rational;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.Toast;

import androidx.media3.common.VideoSize;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Presentation and controls for one Activity. The service owns decoding, queue and checkpoints. */
final class PlaybackScreen {
    private final MainActivity owner;
    private final FrameLayout root;
    private final VideoLibrary library;
    private final LibraryController catalog;
    private final FileCoordinator files;
    private final SharedPreferences options;
    private final Handler ui;
    private CaptionSession captions;
    private PlaybackMenu playbackMenu;
    private AlertDialog resumeDialog;
    private Runnable pendingPlayback,pendingError;
    private final ExecutorService subtitles=Executors.newSingleThreadExecutor();
    private final ExecutorService frames=Executors.newSingleThreadExecutor();
    private SeekPreview scene;
    private SceneCapture capture;
    private long nextBatteryCheck;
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
    private VideoSurface video;
    private boolean fullscreen,privateVideo,resumeAfterPicker;

    PlaybackScreen(MainActivity owner,FrameLayout root,VideoLibrary library,LibraryController catalog,
                   FileCoordinator files,SharedPreferences options,Handler ui) {
        this.owner=owner;
        this.root=root;
        this.library=library;
        this.catalog=catalog;
        this.files=files;
        this.options=options;
        this.ui=ui;
    }

    void bind() {
        bound=owner.bindService(new Intent(owner,PlaybackService.class),connection,Activity.BIND_AUTO_CREATE);
    }
    boolean showing() {return video!=null;}
    boolean busy() {return showing() || pendingPlayback!=null;}
    boolean current(String id) {return videoId!=null && videoId.equals(id);}
    boolean fullscreen() {return fullscreen;}
    BasicPlayer controller() {return controller;}
    CaptionSession captionSession() {return captions;}
    void pauseForCaption() {
        resumeAfterPicker=playback!=null && playback.playing();
        command("pause",0);
    }
    void scheduleLock() {
        if(PrivacyGate.locked(owner))pendingPlayback=null;
        if(playback!=null)playback.scheduleLock();
    }
    void cancelPending() {
        pendingError=pendingPlayback=null;
        if(resumeDialog!=null) {
            resumeDialog.dismiss();
            resumeDialog=null;
        }
    }
    void presentError(Runnable report) {
        pendingError=report;
        showPendingError();
    }
    void restoreBackground() {
        if(video!=null || playback==null || !playback.backgroundActive() || files.openingExternal()
                || !owner.active() || PrivacyGate.locked(owner) || !library.listed(playback.id()))return;
        showVideo(library.target(playback.id()),playback.position());
    }

    void playSaved(String id,List<String> order) {
        requestVideo(id,0,new ArrayList<>(order),false,false,true);
    }

    void captionInset(double fraction) {
        if(captions==null || !Double.isFinite(fraction))return;
        int bottom=(int)Math.round(root.getHeight()*Math.min(.55,Math.max(0,fraction)));
        captions.view.setPadding(0,0,0,bottom);
    }

    private void setFullscreen(boolean value) {
        if(fullscreen==value)return;
        fullscreen=value;
        if(!rotationLocked)updateOrientation();
        owner.systemBars();
        if(controller!=null)controller.setFullscreen(value);
        else if(video!=null)owner.js("fullscreenChanged("+value+")");
    }
    private void updateOrientation() {
        owner.setRequestedOrientation(rotationLocked?ActivityInfo.SCREEN_ORIENTATION_LOCKED:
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
        else owner.js("displayChanged("+JSONObject.quote(videoId)+","+state+")");
    }
    boolean canCapture() {
        return owner.active() && visible && !owner.isDestroyed() && !owner.isFinishing() && !PrivacyGate.locked(owner)
                && !enteringPip && !owner.isInPictureInPictureMode() && video!=null && playback!=null && playback.ready();
    }
    void captureBookmark(java.util.function.Consumer<Bitmap> done) {
        if(capture==null)done.accept(null);
        else capture.bookmark(done);
    }
    boolean canPan() {return video!=null && video.frame.canPan();}

    void adjustLevel(boolean volume,double distance,boolean first) {
        if(video==null || !owner.active() || touchLocked || !Double.isFinite(distance))return;
        if(levels==null)levels=new PlayerLevels(owner);
        int percent=levels.adjust(volume,distance,first);
        if(controller!=null)controller.showLevel(volume,percent);
        else owner.js("levelChanged("+JSONObject.quote(videoId)+","+volume+","+percent+")");
    }

    private void setTouchLocked(boolean locked) {
        if(locked==touchLocked)return;
        cancelInput();
        touchLocked=locked;
        if(controller!=null)controller.setTouchLocked(locked);
        else owner.js("touchLockChanged("+JSONObject.quote(videoId)+","+locked+")");
    }

    boolean holdSpeed(boolean enable) {
        if(enable && (!owner.active() || touchLocked || video==null))return false;
        return playback!=null && playback.ready() && playback.boost(enable);
    }
    void previewScene(int ms,int origin,boolean hold) {
        if(scene==null)return;
        if(ms<0)scene.dismiss();
        else if(owner.active() && visible && !touchLocked && !enteringPip && !owner.isInPictureInPictureMode())
            scene.show(ms,Math.max(0,origin),hold);
    }
    void cancelInput() {
        if(video==null)return;
        if(scene!=null)scene.dismiss();
        holdSpeed(false);
        if(controller!=null)controller.cancelInput();
        else owner.js("cancelGesture()");
    }

    void transform(View overlay,double factor,double x,double y,double nextX,double nextY) {
        if(video==null || !visible || touchLocked)return;
        // Convert overlay coordinates to the video centre, including any cutout margins.
        double cx=video.getLeft()+video.getWidth()*.5-overlay.getLeft();
        double cy=video.getTop()+video.getHeight()*.5-overlay.getTop();
        video.transform(factor,x-cx,y-cy,nextX-cx,nextY-cy);
    }
    private final ServiceConnection connection=new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name,IBinder binder) {
            playback=((PlaybackService.LocalBinder)binder).service();
            playback.scheduleLock();
            playback.observe(new PlaybackService.Listener() {
                @Override public boolean screenVisible() {
                    return visible && (owner.active() || !PrivacyGate.enabled(owner));
                }
                @Override public void track(VideoLibrary.Target item,int start) {showVideo(item,start);}
                @Override public void changed() {sync();}
                @Override public void historyChanged(String id) {
                    if(owner.basic()!=null)historyDirty=true;
                    else if(owner.ready())owner.js("nativeHistory("+JSONObject.quote(id)+","
                            +PlaybackHistory.position(options,id)/1000d+","+options.getLong("seen:"+id,0)
                            +","+PlaybackHistory.status(options,id)+")");
                }
                @Override public void timerExpired() {
                    resumeAfterPicker=false;
                    if(owner.active())Toast.makeText(owner,"취침 타이머로 재생을 멈췄습니다",Toast.LENGTH_SHORT).show();
                }
                @Override public void close(boolean failed) {
                    if(failed)failure();
                    else closePlayer();
                }
            });
            if(pendingPlayback!=null)startPendingPlayback();
            else if(playback.backgroundActive() && owner.active() && owner.ready())catalog.scan(null);
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            playback=null;
            if(video!=null)failure();
        }
    };

    private void startPendingPlayback() {
        if(!owner.active() || playback==null || pendingPlayback==null)return;
        Runnable start=pendingPlayback;
        pendingPlayback=null;
        start.run();
    }

    private void failure() {
        if(privateVideo || playback!=null && playback.privatePlayback()) {
            closePlayer();
            if(owner.active())Toast.makeText(owner,"기록 없이 재생할 수 없습니다.",Toast.LENGTH_SHORT).show();
            return;
        }
        String id=playback==null?videoId:playback.id();
        Throwable error=playback==null?null:playback.failure();
        List<String> order=playback==null?new ArrayList<>():playback.activeOrder();
        int attempted=playback==null?PlaybackHistory.position(options,id):playback.retryPosition();
        boolean external=ExternalVideo.temporary(id);
        closePlayer();
        if(external) {
            files.externalError(error);
            return;
        }
        Runnable retry=id==null || library.find(id)==null?null:()->requestVideo(id,attempted,order,true,true);
        reportError(error,id,retry);
    }

    void reportError(Throwable error,String id,Runnable retry) {
        int code=error instanceof androidx.media3.common.PlaybackException ex?ex.errorCode:0;
        PlaybackIssue issue=PlaybackIssue.classify(code,error);
        JSONObject row=catalog.row(id);
        VideoLibrary.Target file=id==null?null:library.target(id);
        if(row==null && file!=null)row=new JSONObject(java.util.Collections.singletonMap("name",file.name));
        JSONObject info=row;
        pendingError=()->PlaybackErrorDialog.show(owner,owner.dark(),issue,info,files::pickFile,retry);
        showPendingError();
    }

    private void showPendingError() {
        if(!owner.active() || owner.isDestroyed() || owner.isFinishing() || owner.isInPictureInPictureMode() || pendingError==null)return;
        Runnable show=pendingError;
        pendingError=null;
        show.run();
    }
    void closePlayer() {
        if(video!=null)sync();
        command("stop",0);
        if(owner.basic()==null)owner.js("exitPlayer(true)");
    }

    void requestPrivate(String id) {
        if(!owner.active() || video!=null || resumeDialog!=null || pendingPlayback!=null || files.openingExternal()
                || !bound || ExternalVideo.temporary(id) || !library.listed(id))return;
        if(playback==null) {
            pendingPlayback=()->requestPrivate(id);
            return;
        }
        library.cache.privateMode(true);
        owner.privateMode(true);
        privateVideo=true;
        playback.openPrivate(library,id);
    }

    void requestBasicVideo(String id) {
        requestVideo(id,0,owner.basic().playbackOrder(id),false);
    }
    void requestVideo(String id,int saved,List<String> order,boolean resume) {
        requestVideo(id,saved,order,resume,false);
    }
    private void requestVideo(String id,int saved,List<String> order,boolean resume,boolean retry) {
        requestVideo(id,saved,order,resume,retry,false);
    }
    private void requestVideo(String id,int saved,List<String> order,boolean resume,boolean retry,boolean fromSavedList) {
        if(!owner.active() || video!=null || resumeDialog!=null || pendingPlayback!=null || files.openingExternal())return;
        VideoLibrary.Target item=library.target(id);
        if(!library.listed(id)) {reportError(new java.io.FileNotFoundException(),null,null);return;}
        if(!bound) {reportError(null,id,null);return;}
        if(playback==null) {
            pendingPlayback=()->requestVideo(id,saved,order,resume,retry,fromSavedList);
            return;
        }
        // Retrying a failed "start over" must not jump to the old resume point.
        int offset=!retry && (options.getBoolean("webHistoryImported",false) || options.contains("position:"+id))
                ?PlaybackHistory.position(options,id):saved;
        JSONObject row=catalog.row(id);
        int start=PlaybackHistory.resumePoint(offset,row==null?0:row.optDouble("duration",0));
        if(start<1000 || resume || options.getBoolean("autoResume",false)) {
            playback.open(library,order,id,Math.max(0,start),fromSavedList);
            return;
        }
        resumeDialog=new AlertDialog.Builder(owner,owner.dark()?android.R.style.Theme_Material_Dialog_Alert:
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
        else previousOrientation=owner.getRequestedOrientation();
        privateVideo=playback.privatePlayback();
        library.cache.privateMode(privateVideo);
        owner.privateMode(privateVideo);
        videoId=id;
        lastDisplay=lastOptions=null;
        video=new VideoSurface(owner,options.getInt("aspect:"+id,VideoGeometry.FIT),this::displayChanged);
        video.pictureInPicture(owner.isInPictureInPictureMode());
        owner.systemBars();
        root.addView(video,0,new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));
        if(owner.basic()!=null) {
            owner.basic().setVisibility(View.GONE);
            if(controller==null) {
                controller=new BasicPlayer(owner);
                root.addView(controller);
                owner.layoutWindow();
            }
            controller.track(item.name);
        } else {
            String setup=ExternalVideo.temporary(id) && library.external!=null
                    ?"nativeExternal("+library.external.row()+");":"";
            owner.js(setup+"nativeTrack("+JSONObject.quote(id)+","+start+","+playback.muted()+","+privateVideo+")");
        }
        updatePlaybackOptions();
        displayChanged();
        if(visible)video.attach(playback.output());
        captions=new CaptionSession(owner,playback,id,options,subtitles);
        capture=new SceneCapture(owner,playback,video,captions);
        root.addView(captions.view,1,new FrameLayout.LayoutParams(-1,-1));
        if(!privateVideo) {
            scene=new SeekPreview(owner,item.playbackUri,frames);
            root.addView(scene,new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER));
        }
        nextBatteryCheck=0;
        captions.autoLoad(item);
        if(controller!=null)controller.captionInset();
        else owner.js("captionInset()");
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
        else owner.js("nativeOptions("+JSONObject.quote(videoId)+","+state+")");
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
        BatteryManager manager=owner.getSystemService(BatteryManager.class);
        int charge=manager==null?-1:manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        if(charge<0 || charge>100)charge=-1;
        if(controller!=null)controller.battery(charge);
        else owner.js("batteryChanged("+JSONObject.quote(videoId)+","+charge+")");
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
        updateAutomaticPip(playing && !files.choosingCaption() && !files.picking());
        if(controller!=null) {
            controller.sync(playing,ended?length:now,length);
        } else owner.js("tick("+now/1000d+","+length/1000d+","+!playing+","+ended+","+JSONObject.quote(videoId)+")");
    }
    private void releaseSurface() {
        ui.removeCallbacks(clock);
        if(video==null)return;
        TrialScreens.dismiss(owner);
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
            files.cancelCaption();
            captions.close();
            root.removeView(captions.view);
            captions=null;
        }
        resumeAfterPicker=false;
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
                owner.privateMode(false);
            }
            boolean external=library.external!=null;
            library.external=null;
            catalog.afterPlayback(external);
            if(controller!=null) {root.removeView(controller);controller=null;}
            setFullscreen(false);
            if(rotationLocked) {
                rotationLocked=false;
                updateOrientation();
            }
            enteringPip=false;
            if(owner.basic()!=null) {
                if(historyDirty)owner.basic().historyChanged();
                historyDirty=false;
                owner.basic().setVisibility(View.VISIBLE);
            }
            if(owner.browser()!=null)owner.browser().setVisibility(View.VISIBLE);
            owner.systemBars();
            return;
        }
        if(video==null)return;
        if(action.equals("touchLock")) {setTouchLocked(value!=0);return;}
        if(action.equals("boost")) {
            if(!holdSpeed(value!=0) && value!=0)owner.js("cancelGesture()");
            return;
        }
        if(touchLocked && !action.equals("pause"))return;
        if(action.equals("captions")) {
            if(captions!=null && owner.active())captions.open();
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
                Toast.makeText(owner,"동영상을 준비하고 있습니다",Toast.LENGTH_SHORT).show();
            } else if(owner.active() && playbackMenu==null) {
                PlaybackMenu menu=new PlaybackMenu(owner,playback,options);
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
        } catch(IllegalArgumentException | IllegalStateException e){owner.js("toast('이 파일에서는 지원하지 않는 기능입니다')");}
    }

    private boolean supportsPip() {
        return owner.getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE);
    }
    private boolean allowedPip() {
        if(privateVideo || PrivacyGate.enabled(owner) || !supportsPip())return false;
        try {
            android.app.AppOpsManager ops=owner.getSystemService(android.app.AppOpsManager.class);
            int mode=ops.checkOpNoThrow(android.app.AppOpsManager.OPSTR_PICTURE_IN_PICTURE,
                    android.os.Process.myUid(),owner.getPackageName());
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
        boolean enabled=playing && !privateVideo && !PrivacyGate.enabled(owner) && pipPermitted && Controls.autoPip(options);
        if(!enabled && !autoPipArmed)return;
        int width=video.getWidth(),height=video.getHeight();
        if(enabled==autoPipArmed && width==pipWidth && height==pipHeight)return;
        if(!supportsPip())return;
        try {
            owner.setPictureInPictureParams(pipParams(enabled));
            autoPipArmed=enabled;
            pipWidth=width;pipHeight=height;
        } catch(IllegalStateException | IllegalArgumentException | SecurityException unsupported) {
            autoPipArmed=false;
        }
    }

    void onUserLeaveHint() {
        if(Build.VERSION.SDK_INT<31 && Controls.autoPip(options) && !files.picking() && !files.choosingCaption()
                && owner.active() && !owner.isFinishing() && video!=null && playback!=null && playback.playing() && allowedPip())
            enterPip(true);
    }

    private void enterPip(boolean automatic) {
        if(enteringPip || owner.isInPictureInPictureMode())return;
        if(privateVideo || PrivacyGate.enabled(owner)) {
            if(!automatic)Toast.makeText(owner,"개인정보 보호 중에는 화면 속 화면을 사용할 수 없습니다.",Toast.LENGTH_SHORT).show();
            return;
        }
        if(!supportsPip()) {
            if(!automatic)Toast.makeText(owner,"이 기기에서는 화면 속 화면을 지원하지 않습니다",Toast.LENGTH_SHORT).show();
            return;
        }
        if(video==null || playback==null || !playback.ready() || !owner.active()) {
            if(!automatic)Toast.makeText(owner,"동영상이 준비되면 다시 시도해 주세요",Toast.LENGTH_SHORT).show();
            return;
        }
        enteringPip=true;
        cancelInput();
        video.pictureInPicture(true);
        showOverlay(false);
        try {
            if(owner.enterPictureInPictureMode(pipParams(autoPipArmed)))return;
        } catch(IllegalStateException | IllegalArgumentException | SecurityException ignored) {
            // Device policy, app access or the current window mode can prevent PiP.
        }
        enteringPip=false;
        video.pictureInPicture(false);
        showOverlay(true);
        if(!automatic)Toast.makeText(owner,"화면 속 화면을 열 수 없습니다. 앱의 화면 속 화면 권한을 확인하세요.",Toast.LENGTH_LONG).show();
    }

    private void showOverlay(boolean show) {
        View overlay=controller!=null?controller:owner.browser();
        if(overlay==null || video==null)return;
        overlay.setVisibility(show?View.VISIBLE:View.INVISIBLE);
        if(show) {
            if(controller!=null)controller.reveal();
            else owner.js("if(current)reveal()");
        }
    }

    void pictureInPictureChanged(boolean pip) {
        if(pip)TrialScreens.dismiss(owner);
        enteringPip=false;
        if(video!=null)video.pictureInPicture(pip);
        showOverlay(!pip);
        if(!pip)showPendingError();
        if(captions!=null)captions.style();
        if(pip)captionInset(0);
    }

    boolean back() {
        if(video!=null && touchLocked)setTouchLocked(false);
        else if(video!=null && fullscreen)setFullscreen(false);
        else if(owner.basic()!=null && video!=null)command("stop",0);
        else return false;
        return true;
    }
    void start() {visible=true;}
    private boolean audioInBackground() {
        return playback!=null && playback.backgroundActive() && !owner.isFinishing() && !owner.isInPictureInPictureMode();
    }
    private boolean interrupted() {
        return playback!=null && playback.interrupted();
    }
    void pause() {
        if(capture!=null)capture.hide();
        if(privateVideo && !files.choosingCaption())closePlayer();
        cancelInput();
        if(levels!=null)levels.applyBrightness(false);
        if(video!=null && !enteringPip && !owner.isInPictureInPictureMode() && !autoPipArmed
                && !audioInBackground() && !interrupted() && !owner.isInMultiWindowMode())command("pause",0);
    }

    void resume() {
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
        if(video!=null && !owner.isInPictureInPictureMode()) {
            if(resumeAfterPicker && !files.choosingCaption()) {
                resumeAfterPicker=false;
                command("resume",0);
            }
            if(levels!=null)levels.applyBrightness(true);
            enteringPip=false;
            video.pictureInPicture(false);
            showOverlay(true);
        }
        files.finishPicking();
        if(video!=null && playback!=null)updateAutomaticPip(playback.playing() && !files.choosingCaption());
    }

    void stop() {
        visible=false;
        ui.removeCallbacks(clock);
        if(video!=null) {
            boolean retain=owner.isInMultiWindowMode() || owner.isChangingConfigurations();
            if(retain && !audioInBackground() && !interrupted())command("pause",0);
            if(retain || files.choosingCaption() || audioInBackground() || interrupted()) {
                sync();
                video.attach(null);
            } else closePlayer();
        }
    }

    void destroy() {
        cancelPending();
        if(playback!=null)playback.observe(null);
        if(audioInBackground())releaseSurface();
        else command("stop",0);
        if(bound)owner.unbindService(connection);
        subtitles.shutdownNow();
        frames.shutdown();
    }
}
