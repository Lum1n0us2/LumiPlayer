package kr.lumi.player;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.app.RecoverableSecurityException;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.text.format.Formatter;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.Toast;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;

/** One short-lived operation. All provider I/O is serialized with library scans.
 * A folder is only a selection constraint. Only opaque, known video IDs cross the bridge. */
final class FileBatch {
    private static final int DESTINATION=31, TRASH=32, WRITE=33, DOCUMENT=34, LEGACY=35, RECOVER=36;
    private static final int CHUNK=200;
    private static final String STORAGE=Manifest.permission.WRITE_EXTERNAL_STORAGE;
    private static final int READ=Intent.FLAG_GRANT_READ_URI_PERMISSION;
    private static final int EDIT=Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
    private final MainActivity owner;
    private final VideoLibrary library;
    private final ContentResolver resolver;
    private final Executor worker;
    private final Runnable done;
    private final List<Entry> entries=new ArrayList<>();
    private final ArrayDeque<Entry> trash=new ArrayDeque<>(), permanent=new ArrayDeque<>();
    private final List<Entry> group=new ArrayList<>();
    private AlertDialog progress;
    private ProgressBar meter;
    private int waiting,chunkSize=CHUNK;
    private boolean moving,folder,finished;
    private volatile boolean cancelled;
    private VideoTransfer transfer;
    private String destination="",notice="";
    private int success,failed,skipped;
    private long lastUpdate;

    private static final class Entry {
        final String id;
        final VideoLibrary.Target source;
        long bytes;
        Uri media,writeUri;
        boolean retained;
        VideoTransfer.Result copy;
        boolean moved;
        Entry(String id,VideoLibrary.Target source,long bytes) {
            this.id=id;
            this.source=source;
            this.writeUri=source.uri;
            this.bytes=bytes;
        }
    }

    FileBatch(MainActivity owner,VideoLibrary library,Executor worker,Runnable done) {
        this.owner=owner;
        this.library=library;
        this.resolver=owner.getContentResolver();
        this.worker=worker;
        this.done=done;
    }

    void start(String action,List<String> ids,boolean includesFolder) {
        folder=includesFolder;
        Set<Uri> unique=new HashSet<>();
        for(String id:ids) {
            VideoLibrary.Target source=library.target(id);
            if(source==null || source.uri==null || !ContentResolver.SCHEME_CONTENT.equals(source.uri.getScheme())) {
                stop("목록이 변경되었습니다. 다시 선택해 주세요.");
                return;
            }
            if(unique.add(source.uri))entries.add(new Entry(id,source,library.size(id)));
        }
        if(entries.isEmpty() || action==null) {stop(null);return;}
        switch(action) {
            case "share" -> share();
            case "remove" -> {
                if(folder){stop(null);return;}
                confirm("목록에서 제거할까요?",summary(entries)+"\n\n직접 연 파일의 개별 접근 권한만 반환합니다. 원본과 재생 기록은 유지됩니다. 기기 동영상 접근 권한이 있으면 목록에 계속 표시될 수 있습니다.",
                        "제거",this::forget,()->stop(null));
            }
            case "delete" -> {
                showProgress("동영상 확인 중");
                worker.execute(this::classify);
            }
            case "move","copy" -> {
                moving=action.equals("move");
                pick(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                        .addFlags(READ|EDIT|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                                |Intent.FLAG_GRANT_PREFIX_URI_PERMISSION),DESTINATION);
            }
            default -> stop(null);
        }
    }

    private void share() {
        ArrayList<Uri> streams=new ArrayList<>();
        for(Entry entry:entries)streams.add(entry.source.playbackUri);
        boolean many=streams.size()>1;
        Intent share=new Intent(many?Intent.ACTION_SEND_MULTIPLE:Intent.ACTION_SEND).setType("video/*");
        ClipData clip=ClipData.newRawUri("동영상",streams.get(0));
        for(int i=1;i<streams.size();i++)clip.addItem(new ClipData.Item(streams.get(i)));
        share.setClipData(clip);
        share.addFlags(READ);
        if(many)share.putParcelableArrayListExtra(Intent.EXTRA_STREAM,streams);
        else share.putExtra(Intent.EXTRA_STREAM,streams.get(0));
        try {owner.startActivity(Intent.createChooser(share,"동영상 공유"));stop(null);}
        catch(RuntimeException unavailable) {stop("동영상을 공유할 수 없습니다.");}
    }

    private void forget() {
        showProgress("목록에서 제거 중");
        worker.execute(()->{
            boolean stillVisible=false;
            for(Entry e:entries) {
                if(cancelled)break;
                try {
                    if(library.forget(e.id)) {
                        success++;
                        stillVisible|=MediaStore.AUTHORITY.equals(e.source.uri.getAuthority());
                    } else skipped++;
                } catch(RuntimeException revoked) {failed++;}
                update(e,0,true);
            }
            if(stillVisible)notice="개별 권한을 반환했습니다. 기기 동영상 접근 권한으로 일부 영상이 계속 보입니다.";
            ui(this::report);
        });
    }

    private void destination(Intent data) {
        Uri tree=data==null?null:data.getData();
        if(tree==null || !DocumentsContract.isTreeUri(tree) || (data.getFlags()&(READ|EDIT))!=(READ|EDIT)) {
            stop("선택한 폴더에 읽기 및 쓰기 권한이 필요합니다.");return;
        }
        try {
            transfer=new VideoTransfer(resolver,tree);
            destination=DocumentsContract.getTreeDocumentId(tree);
        } catch(RuntimeException invalid) {stop("대상 폴더를 열 수 없습니다.");return;}
        EditText folderName=new EditText(owner);
        folderName.setSingleLine();
        folderName.setHint("새 폴더 이름 (선택)");
        int gap=Math.round(20*owner.getResources().getDisplayMetrics().density);
        String label=moving?"이동":"복사";
        AlertDialog dialog=new AlertDialog.Builder(owner).setTitle(label+"할 폴더의 중복 파일 처리")
                .setMessage(summary(entries)+"\n대상 폴더 · "+destination+"\n\n같은 이름의 파일이 있으면 어떻게 할까요? 기존 파일은 덮어쓰지 않습니다."
                        +(moving?"\n\n사본을 검증한 뒤 원본을 지우기 전에 다시 확인합니다.":""))
                .setPositiveButton("다른 이름으로 저장",(d,i)->copy(true,folderName.getText().toString().trim()))
                .setNegativeButton("건너뛰기",(d,i)->copy(false,folderName.getText().toString().trim()))
                .setNeutralButton("취소",(d,i)->stop(null)).setOnCancelListener(d->stop(null)).create();
        dialog.setView(folderName,gap,0,gap,0);
        dialog.show();
    }

    private void copy(boolean renameDuplicates,String folderName) {
        showProgress("복사 및 검증 중");
        worker.execute(()->{
            if(!folderName.isEmpty()) {
                try {
                    Uri child=transfer.createFolder(folderName,()->cancelled);
                    transfer=new VideoTransfer(resolver,child);
                    destination=DocumentsContract.getDocumentId(child);
                } catch(IOException | RuntimeException unavailable) {
                    ui(()->stop(cancelled?null:"새 폴더를 만들 수 없습니다. 이름과 쓰기 권한을 확인해 주세요."));
                    return;
                }
            }
            for(Entry e:entries) {
                if(cancelled)break;
                update(e,0,true);
                try {
                    e.copy=transfer.copy(e.source,renameDuplicates,()->cancelled,
                            count->update(e,count,false));
                    if(e.copy==null)skipped++;
                    else {
                        success++;
                        e.bytes=e.copy.size;
                        e.retained=library.rememberOutput(e.copy.uri);
                        if(!e.retained)notice="대상 폴더 권한을 저장할 수 없어 원본을 유지했습니다. 다시 열 때 사본을 직접 선택해야 할 수 있습니다.";
                    }
                } catch(IOException | RuntimeException problem) {
                    if(e.copy==null) {
                        if(!cancelled)failed++;
                        if(problem.getSuppressed().length>0)notice="정리하지 못한 미완료 사본이 있을 수 있습니다. 대상 폴더를 확인해 주세요.";
                        else if(!cancelled)notice="복사에 실패한 원본은 유지했습니다. 저장 공간과 접근 권한을 확인해 주세요.";
                    } else {
                        notice="대상 폴더의 접근 권한을 확인할 수 없어 원본을 유지했습니다.";
                        cancelled=true;
                    }
                }
                update(e,0,true);
            }
            if(moving && !cancelled && success>0)classify();
            else ui(this::report);
        });
    }

    private boolean valid(Entry e) {
        Uri uri=e.source.uri;
        String type=resolver.getType(uri);
        if(type==null || !type.startsWith("video/"))return false;
        try(Cursor c=resolver.query(uri,new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE},null,null,null)) {
            if(c==null || !c.moveToFirst() || !e.source.name.equals(c.getString(0)))return false;
            long actual=c.isNull(1)?-1:c.getLong(1);
            if(e.bytes>=0 && actual>=0 && e.bytes!=actual)return false;
            if(actual>=0 || e.copy==null)e.bytes=actual;
            return true;
        }
    }

    private Uri mediaUri(Uri uri) {
        if(Build.VERSION.SDK_INT<30)return null;
        if(MediaStore.AUTHORITY.equals(uri.getAuthority()))return uri;
        try {
            Uri media=MediaStore.getMediaUri(owner,uri);
            if(media!=null && MediaStore.AUTHORITY.equals(media.getAuthority())) {
                String type=resolver.getType(media);
                if(type!=null && type.startsWith("video/"))return media;
                throw new SecurityException("Cannot verify media type");
            }
        } catch(UnsupportedOperationException | IllegalArgumentException unavailable) {
            // No MediaStore equivalent for this document provider.
        }
        return null;
    }

    private void classify() {
        Set<Uri> unique=new HashSet<>();
        for(Entry e:entries) {
            if(cancelled)break;
            if(moving && (e.copy==null || !e.retained))continue;
            try {
                if(!valid(e)) {if(!moving)failed++;continue;}
                e.media=mediaUri(e.source.uri);
                if(!unique.add(e.media==null?e.source.uri:e.media)){if(!moving)skipped++;continue;}
                if(RemovalPolicy.choose(true,e.media!=null,folder,e.bytes)==RemovalPolicy.TRASH)trash.add(e);
                else fallback(e);
            } catch(RuntimeException revoked) {if(!moving)failed++;}
        }
        ui(()->{
            hideProgress();
            if(cancelled){report();return;}
            if(trash.isEmpty()){permanentPrompt();return;}
            String info=summary(trash)+"\n\n선택한 동영상만 시스템 휴지통으로 보냅니다. 다른 파일과 폴더는 유지됩니다.";
            if(moving)info+="\n\n검증된 사본이 있습니다. 취소하면 두 위치에 모두 남습니다.";
            confirm(moving?"원본을 휴지통으로 보낼까요?":"휴지통으로 보낼까요?",info,"휴지통으로",this::nextTrash,this::report);
        });
    }

    private void fallback(Entry e) {
        if(RemovalPolicy.choose(true,false,folder,e.bytes)==RemovalPolicy.CONFIRM_PERMANENT) {
            permanent.add(e);
        } else {
            if(!moving)skipped++;
            notice=folder?"휴지통을 지원하지 않는 영상은 폴더 선택으로 영구 삭제할 수 없습니다."
                    :"용량을 확인할 수 없는 영상은 삭제하지 않았습니다.";
        }
    }

    // Trash approval deletes nothing permanently. Denial is never a reason to
    // offer a more destructive option. A move requests write access instead,
    // so both files can be checked again *after* the system consent screen.
    private void nextTrash() {
        if(cancelled){report();return;}
        if(trash.isEmpty()){permanentPrompt();return;}
        group.clear();
        List<Uri> uris=new ArrayList<>();
        while(!trash.isEmpty() && group.size()<chunkSize) {
            Entry entry=trash.remove();
            group.add(entry);
            uris.add(entry.media);
        }
        if(Build.VERSION.SDK_INT<30){report();return;}
        try {
            PendingIntent consent=moving?MediaStore.createWriteRequest(resolver,uris)
                    :MediaStore.createTrashRequest(resolver,uris,true);
            launch(consent,moving?WRITE:TRASH);
        } catch(IllegalArgumentException | UnsupportedOperationException unsupported) {
            // One incompatible URI must not downgrade its siblings to permanent deletion.
            if(group.size()>1) {
                chunkSize=Math.max(1,group.size()/2);
                for(int i=group.size()-1;i>=0;i--)trash.addFirst(group.get(i));
            } else if(!moving)fallback(group.get(0));
            else notice="원본 변경 권한을 요청할 수 없어 사본으로 유지했습니다.";
            owner.getWindow().getDecorView().post(()->ui(this::nextTrash));
        } catch(RuntimeException denied) {report();}
    }

    private void permanentPrompt() {
        if(permanent.isEmpty() || cancelled){report();return;}
        String message=summary(permanent)+"\n\n시스템 휴지통을 사용할 수 없습니다. 영구 삭제하면 되돌릴 수 없습니다."
                +(moving?"\n\n원본을 남기려면 취소하세요. 검증된 사본은 그대로 유지됩니다.":"");
        confirm(moving?"원본을 영구 삭제할까요?":"동영상을 영구 삭제할까요?",message,"영구 삭제",()->{
            if(Build.VERSION.SDK_INT<29 && owner.checkSelfPermission(STORAGE)!=PackageManager.PERMISSION_GRANTED
                    && permanent.stream().anyMatch(e->MediaStore.AUTHORITY.equals(e.source.uri.getAuthority()))) {
                waiting=LEGACY;
                owner.requestPermissions(new String[]{STORAGE},LEGACY);
            } else nextPermanent();
        },this::report);
    }

    private void nextPermanent() {
        if(cancelled || permanent.isEmpty()){report();return;}
        group.clear();
        Entry e=permanent.remove();
        group.add(e);
        Uri uri=e.source.uri;
        if(MediaStore.AUTHORITY.equals(uri.getAuthority())) {
            if(Build.VERSION.SDK_INT>=30) {
                try {launch(MediaStore.createWriteRequest(resolver,Collections.singleton(uri)),RECOVER);}
                catch(RuntimeException denied){report();}
            } else erase(false,false);
        } else if(owner.checkUriPermission(uri,android.os.Process.myPid(),android.os.Process.myUid(),EDIT)
                ==PackageManager.PERMISSION_GRANTED) {
            erase(false,true);
        } else {
            confirm("원본 변경 권한",e.source.name+"\n\n다음 화면에서 같은 동영상을 선택해 주세요.","파일 선택",()->pick(
                    new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("video/*")
                            .putExtra(DocumentsContract.EXTRA_INITIAL_URI,uri).addFlags(READ|EDIT),DOCUMENT),this::report);
        }
    }

    private void erase(boolean toTrash,boolean granted) {
        showProgress(moving?"사본과 원본 확인 중":toTrash?"휴지통으로 보내는 중":"영구 삭제 중");
        worker.execute(()->{
            for(Entry e:group) {
                if(cancelled)break;
                try {
                    if(!valid(e) || (moving && !transfer.unchanged(e.source,e.copy,()->cancelled)))
                        throw new IOException("File changed");
                    if(cancelled)break;
                    if(toTrash && Build.VERSION.SDK_INT>=30) {
                        if(!e.media.equals(mediaUri(e.source.uri)))throw new IOException("Media changed");
                        ContentValues values=new ContentValues();
                        values.put(MediaStore.MediaColumns.IS_TRASHED,1);
                        if(resolver.update(e.media,values,null,null)!=1)throw new IOException();
                    } else if(!toTrash && !folder && e.bytes>=0) {
                        if(MediaStore.AUTHORITY.equals(e.source.uri.getAuthority())) {
                            if(resolver.delete(e.source.uri,null,null)!=1)throw new IOException();
                        } else if(!DocumentsContract.isDocumentUri(owner,e.writeUri)
                                || !DocumentsContract.deleteDocument(resolver,e.writeUri))throw new IOException();
                    } else throw new IOException();
                    if(moving)e.moved=true;
                    else success++;
                    library.retired(e.id,moving?e.copy.uri:null,!toTrash);
                } catch(IOException | RuntimeException problem) {
                    if(!granted && Build.VERSION.SDK_INT==29 && problem instanceof RecoverableSecurityException recoverable) {
                        ui(()->{hideProgress();if(cancelled)report();else launch(recoverable.getUserAction().getActionIntent(),RECOVER);});
                        return;
                    }
                    if(!moving && !cancelled)failed++;
                    if(!cancelled)notice="변경된 파일 또는 권한을 확인할 수 없는 파일은 처리하지 않았습니다.";
                }
                update(e,0,true);
            }
            ui(()->{hideProgress();if(toTrash)nextTrash();else nextPermanent();});
        });
    }

    private void pick(Intent intent,int request) {
        waiting=request;
        try {owner.startActivityForResult(intent,request);}
        catch(RuntimeException invalid) {stop("파일 선택기를 열 수 없습니다.");}
    }

    private void launch(PendingIntent approval,int request) {
        waiting=request;
        try {owner.startIntentSenderForResult(approval.getIntentSender(),request,null,0,0,0);}
        catch(IntentSender.SendIntentException | RuntimeException unavailable) {
            notice="시스템 승인을 요청할 수 없습니다.";
            report();
        }
    }

    void permissionResult(int request,int[] results) {
        if(request!=LEGACY || waiting!=request)return;
        waiting=0;
        if(results.length>0 && results[0]==PackageManager.PERMISSION_GRANTED)nextPermanent();
        else report();
    }

    void result(int request,int result,Intent data) {
        if(finished || request!=waiting || waiting==0)return;
        waiting=0;
        if(result!=Activity.RESULT_OK) {
            if(request==DESTINATION)stop(null);
            else report();
            return;
        }
        switch(request) {
            case DESTINATION -> destination(data);
            case TRASH -> {
                // Android completed these exact, explicitly approved media operations.
                success+=group.size();
                nextTrash();
            }
            case WRITE -> erase(true,true);
            case RECOVER -> erase(false,true);
            case DOCUMENT -> {
                Uri expected=group.get(0).source.uri;
                if(data!=null && library.sameDocument(expected,data.getData()) && (data.getFlags()&EDIT)!=0) {
                    group.get(0).writeUri=data.getData();
                    erase(false,true);
                } else {
                    notice="같은 파일의 변경 권한이 없어 원본을 유지했습니다.";
                    report();
                }
            }
        }
    }

    private String summary(java.util.Collection<Entry> items) {
        long bytes=0;
        boolean unknown=false;
        for(Entry e:items) {
            if(e.bytes<0)unknown=true;
            else bytes+=e.bytes;
        }
        String size=Formatter.formatFileSize(owner,bytes)+(unknown?" + 일부 용량 미상":"");
        String title=items.size()==1?items.iterator().next().source.name+"\n":"";
        return title+"동영상 "+items.size()+"개 · "+size;
    }

    private void confirm(String title,String message,String action,Runnable yes,Runnable no) {
        new AlertDialog.Builder(owner).setTitle(title).setMessage(message)
                .setPositiveButton(action,(d,i)->yes.run())
                .setNegativeButton("취소",(d,i)->no.run()).setOnCancelListener(d->no.run()).show();
    }

    private String counts() {
        return "성공 "+success+"  ·  건너뜀 "+skipped+"  ·  실패 "+failed;
    }

    private void showProgress(String title) {
        meter=new ProgressBar(owner,null,android.R.attr.progressBarStyleHorizontal);
        meter.setMax(1000);
        int padding=Math.round(22*owner.getResources().getDisplayMetrics().density);
        meter.setPadding(padding,0,padding,padding);
        progress=new AlertDialog.Builder(owner).setTitle(title).setMessage(counts()).setView(meter)
                .setCancelable(false).setNegativeButton("작업 취소",null).show();
        progress.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v->{
            cancelled=true;
            v.setEnabled(false);
            progress.setMessage("취소 중입니다. 완료된 파일은 유지됩니다.");
        });
    }

    private void update(Entry entry,long bytes,boolean force) {
        long now=SystemClock.elapsedRealtime();
        if(!force && now-lastUpdate<180)return;
        lastUpdate=now;
        int complete=success+failed+skipped;
        double fraction=entry.bytes>0?Math.min(.99,bytes/(double)entry.bytes):0;
        int value=(int)(1000*(complete+fraction)/entries.size());
        String message=entry.source.name+"\n"+complete+" / "+entries.size()+"  ·  "+Math.min(100,value/10)+"%\n"+counts();
        ui(()->{
            if(progress==null || cancelled)return;
            meter.setProgress(value);
            progress.setMessage(message);
        });
    }

    private void hideProgress() {
        if(progress!=null)progress.dismiss();
        progress=null;
    }

    private void report() {
        if(finished)return;
        hideProgress();
        int left=entries.size()-success-failed-skipped;
        skipped+=Math.max(0,left);
        StringBuilder message=new StringBuilder(counts());
        if(!notice.isEmpty())message.append("\n\n").append(notice);
        if(moving) {
            int moved=0;
            for(Entry e:entries)if(e.moved)moved++;
            message.append("\n이동 ").append(moved).append("개 · 복사로 유지 ").append(success-moved).append("개");
            for(Entry e:entries)if(e.copy!=null && !e.moved) {
                String location=e.source.path+e.source.name;
                if(DocumentsContract.isDocumentUri(owner,e.source.uri))
                    location=e.source.uri.getAuthority()+" / "+DocumentsContract.getDocumentId(e.source.uri);
                message.append("\n\n원본 · ").append(location)
                        .append("\n사본 · ").append(destination).append('/').append(e.copy.name);
            }
        }
        new AlertDialog.Builder(owner).setTitle(cancelled?"작업 취소됨":"작업 결과")
                .setMessage(message).setPositiveButton("확인",null).show();
        stop(null);
    }

    private void ui(Runnable task) {
        owner.runOnUiThread(()->{if(!finished && !owner.isFinishing() && !owner.isDestroyed())task.run();});
    }

    private void stop(String note) {
        if(finished)return;
        finished=true;
        hideProgress();
        if(note!=null)Toast.makeText(owner,note,Toast.LENGTH_LONG).show();
        done.run();
    }

    void destroy() {
        cancelled=finished=true;
        hideProgress();
    }
}
