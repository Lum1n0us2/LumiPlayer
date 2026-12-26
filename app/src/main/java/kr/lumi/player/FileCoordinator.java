package kr.lumi.player;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Handler;
import android.widget.Toast;

import java.io.IOException;
import java.util.concurrent.Executor;

/** Resolves file and picker lifetimes, including untrusted one-use ACTION_VIEW grants.
 * The Activity delivers results only after the privacy gate has admitted the user. */
final class FileCoordinator {
    private static final int OPEN=11,CAPTION=13,RESELECT=14;
    private final MainActivity owner;
    private final VideoLibrary library;
    private final LibraryController catalog;
    private final MediaAccess permissions;
    private final Handler ui;
    private final Executor worker,images;
    final FileActions actions;
    final BackupDialogs backups;
    private Intent incoming;
    private int viewRevision;
    private boolean openingExternal,picking,rememberCaption;
    private Runnable externalResult;
    private CaptionSession captionPickerTarget;
    private Bitmap pendingScene;
    private boolean savingScene;

    FileCoordinator(MainActivity owner,VideoLibrary library,LibraryController catalog,MediaAccess permissions,
                    SharedPreferences options,Handler ui,Executor worker,Executor images) {
        this.owner=owner;
        this.library=library;
        this.catalog=catalog;
        this.permissions=permissions;
        this.ui=ui;
        this.worker=worker;
        this.images=images;
        actions=new FileActions(owner,library,worker,()->catalog.scan(null));
        backups=new BackupDialogs(owner,options,worker);
    }

    boolean busy() {return actions.busy();}
    boolean picking() {return picking;}
    boolean openingExternal() {return openingExternal;}
    boolean choosingCaption() {return captionPickerTarget!=null;}
    boolean savingScene() {return savingScene;}
    void cancelCaption() {
        captionPickerTarget=null;
        rememberCaption=false;
    }
    void accept(Intent intent) {
        if(intent==null || !Intent.ACTION_VIEW.equals(intent.getAction()))return;
        if(owner.active() && !PrivacyGate.locked(owner))receiveIntent(intent);
        else incoming=intent;
    }
    void resume() {
        Intent launch=incoming;
        incoming=null;
        if(launch!=null)receiveIntent(launch);
    }
    void finishPicking() {picking=false;}
    void destroy() {
        viewRevision++;
        externalResult=null;
        incoming=null;
        if(pendingScene!=null)pendingScene.recycle();
        actions.destroy();
    }

    private void receiveIntent(Intent intent) {
        if(intent==null || !Intent.ACTION_VIEW.equals(intent.getAction()))return;
        // A return from Recents must not replay a stale, possibly revoked grant.
        owner.setIntent(new Intent(owner,MainActivity.class).setAction(Intent.ACTION_MAIN));
        if((intent.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)==0)
            openExternal(intent.getData(),intent.getType());
    }

    private void openExternal(Uri uri,String type) {
        int revision=++viewRevision;
        openingExternal=true;
        externalResult=null;
        owner.player().cancelPending();
        catalog.dismissLists();
        worker.execute(()->{
            try {
                ExternalVideo file=ExternalVideo.inspect(owner.getContentResolver(),uri,type);
                ui.post(()->externalReady(revision,()->{
                    if(owner.player().showing())owner.player().closePlayer();
                    library.external=file;
                    owner.player().requestVideo(file.id,0,java.util.Collections.singletonList(file.id),true);
                }));
            } catch(IOException | RuntimeException error) {
                ui.post(()->externalReady(revision,()->externalError(error)));
            }
        });
    }

    private void externalReady(int revision,Runnable result) {
        if(revision!=viewRevision || owner.isDestroyed() || owner.isFinishing())return;
        externalResult=result;
        deliverExternal();
    }

    void deliverExternal() {
        if(!owner.active() || !owner.ready() || permissions.requesting() || picking || busy() || externalResult==null)return;
        Runnable result=externalResult;
        externalResult=null;
        openingExternal=false;
        result.run();
    }

    void externalError(Throwable error) {
        int code=error instanceof androidx.media3.common.PlaybackException ex?ex.errorCode:0;
        PlaybackIssue issue=PlaybackIssue.classify(code,error);
        String message=issue==PlaybackIssue.PERMISSION || issue==PlaybackIssue.MISSING?
                "동영상 접근 권한이 만료되었거나 파일을 찾을 수 없습니다. 파일을 다시 선택해 주세요.":
                "읽을 수 있는 동영상 파일을 선택해 주세요.";
        Runnable report=()->new AlertDialog.Builder(owner).setTitle("외부 동영상을 열 수 없습니다")
                .setMessage(message).setNegativeButton("닫기",null)
                .setPositiveButton("파일 다시 선택",(d,i)->{
                    Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("video/*")
                            .addCategory(Intent.CATEGORY_OPENABLE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    try {
                        picking=true;
                        owner.startActivityForResult(intent,RESELECT);
                    } catch(ActivityNotFoundException unavailable) {
                        picking=false;
                        Toast.makeText(owner,"파일 선택기를 열 수 없습니다.",Toast.LENGTH_SHORT).show();
                    }
                }).show();
        if(!catalog.published() && !owner.player().showing())catalog.scan(null);
        owner.player().presentError(report);
    }

    void pickFile() {
        Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("video/*")
                .addCategory(Intent.CATEGORY_OPENABLE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try { picking=true; owner.startActivityForResult(intent,OPEN); }
        catch(ActivityNotFoundException e) {
            picking=false;
            Toast.makeText(owner,"파일 선택기를 열 수 없습니다",Toast.LENGTH_SHORT).show();
        }
    }
    void pickCaption(boolean remember) {
        CaptionSession captions=owner.player().captionSession();
        if(captions==null || !owner.active() || picking)return;
        Intent picker=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
                .addCategory(Intent.CATEGORY_OPENABLE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        rememberCaption=remember && captions.canRemember();
        if(rememberCaption)picker.addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        // Providers use unrelated MIME types (including plain text) for subtitle files.
        try {
            owner.startActivityForResult(picker,CAPTION);
            captionPickerTarget=captions;
            picking=true;
            owner.player().pauseForCaption();
        } catch(ActivityNotFoundException e) {
            Toast.makeText(owner,"자막 파일 선택기를 열 수 없습니다",Toast.LENGTH_SHORT).show();
        }
    }

    void handleResult(int request,int result,Intent data) {
        if(backups.result(request,result,data))return;
        if(request==CAPTION) {
            CaptionSession captions=owner.player().captionSession();
            if(captions!=null && captions==captionPickerTarget && result==Activity.RESULT_OK && data!=null && data.getData()!=null)
                captions.selected(data.getData(),rememberCaption,data.getFlags());
            cancelCaption();
            return;
        }
        if(request==RESELECT) {
            picking=false;
            if(result==Activity.RESULT_OK && data!=null && data.getData()!=null)openExternal(data.getData(),"video/*");
            return;
        }
        if(request!=OPEN) {actions.result(request,result,data);return;}
        Uri uri=result==Activity.RESULT_OK && data!=null?data.getData():null;
        if(uri!=null) {
            try {owner.getContentResolver().takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);}
            catch(SecurityException ignored) {}
            catalog.scan(uri);
        }
    }
    void permissionReceived(int request,int[] results) {
        if(permissions.publishResult(request)) {
            Bitmap pending=pendingScene;
            pendingScene=null;
            if(pending==null)return;
            if(permissions.canPublish())saveScene(pending);
            else {
                pending.recycle();
                Toast.makeText(owner,"사진 저장 권한이 없어 장면을 저장하지 않았습니다.",Toast.LENGTH_LONG).show();
            }
            return;
        }
        if(permissions.readResult(request)) {
            if(owner.ready())catalog.scan(null);
        } else actions.permissionResult(request,results);
    }

    void saveScene(Bitmap frame) {
        if(pendingScene!=null || savingScene) {
            frame.recycle();
            Toast.makeText(owner,"이전 장면을 저장하고 있습니다.",Toast.LENGTH_SHORT).show();
            return;
        }
        if(!permissions.canPublish()) {
            pendingScene=frame;
            try {permissions.requestPublish();}
            catch(RuntimeException denied) {
                pendingScene=null;
                frame.recycle();
                Toast.makeText(owner,"사진 저장 권한을 요청할 수 없습니다.",Toast.LENGTH_LONG).show();
            }
            return;
        }
        savingScene=true;
        images.execute(()->{
            String result;
            try {
                String path=SceneGallery.save(owner.getApplicationContext(),frame);
                result="장면을 저장했습니다.\n"+path;
            } catch(IOException | RuntimeException | OutOfMemoryError failure) {
                result="장면 저장에 실패했습니다. 저장 공간과 권한을 확인해 주세요.";
            } finally {frame.recycle();}
            String message=result;
            ui.post(()->{
                savingScene=false;
                owner.whenActive(()->Toast.makeText(owner,message,Toast.LENGTH_LONG).show());
            });
        });
    }

}
