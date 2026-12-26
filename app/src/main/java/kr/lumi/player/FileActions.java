package kr.lumi.player;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.app.RecoverableSecurityException;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.MediaStore.Video.Media;
import android.text.InputType;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/** A single consent flow shared by both library views. No path received from JS
 * is ever used as a filesystem path or a document grant. */
final class FileActions {
    private static final int MEDIA_CONSENT=21, TREE=22, DOCUMENT=23, LEGACY_WRITE=24;
    private static final String STORAGE=LinkedFolders.AUTHORITY;
    private static final String WRITE=Manifest.permission.WRITE_EXTERNAL_STORAGE;
    private final MainActivity owner;
    private final VideoLibrary library;
    private final ContentResolver resolver;
    private final Executor worker;
    private final Consumer<String> refresh;
    private VideoLibrary.Target target;
    private String key, newName;
    private boolean deleting;

    FileActions(MainActivity owner, VideoLibrary library, Executor worker, Consumer<String> refresh) {
        this.owner=owner;
        this.library=library;
        this.worker=worker;
        this.refresh=refresh;
        resolver=owner.getContentResolver();
    }

    boolean busy() {return target!=null;}

    void edit(boolean folder,String id,boolean delete) {
        if(busy() || id==null || owner.isFinishing() || owner.isDestroyed())return;
        VideoLibrary.Target item=library.target(id);
        if(item==null || folder!=(item.uri==null)) {
            message(folder?"저장소나 가상 폴더는 변경할 수 없습니다":"동영상을 찾을 수 없습니다");
            return;
        }
        key=id;
        target=item;
        deleting=delete;
        AlertDialog.Builder builder=new AlertDialog.Builder(owner)
                .setNegativeButton("취소",(d,i)->cancel()).setOnCancelListener(d->cancel());
        String instruction=folder?"\n\n다음 화면에서 같은 폴더를 선택해 주세요.":"";
        if(delete) {
            String label=folder?item.path:item.path+item.name;
            builder.setTitle(folder?"폴더를 삭제할까요?":"동영상을 삭제할까요?")
                    .setMessage(label+"\n\n"+(folder?
                            "하위 폴더와 동영상 이외의 파일도 모두 삭제됩니다.":"이 동영상이 기기에서 삭제됩니다.")
                            +" 되돌릴 수 없습니다."+instruction)
                    .setPositiveButton("삭제",(d,i)->authorize()).show();
            return;
        }
        int dot=folder?-1:item.name.lastIndexOf('.');
        String suffix=dot>0?item.name.substring(dot):"";
        EditText input=new EditText(owner);
        input.setSingleLine();
        input.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setText(dot>0?item.name.substring(0,dot):item.name);
        input.setSelectAllOnFocus(true);
        input.setHint("새 이름");
        int gap=Math.round(20*owner.getResources().getDisplayMetrics().density);
        String note=folder?item.path+instruction:suffix.isEmpty()?"새 이름을 입력해 주세요.":"확장자 "+suffix+"는 유지됩니다.";
        AlertDialog dialog=builder.setTitle("이름 변경").setMessage(note)
                .setPositiveButton("변경",null).create();
        dialog.setView(input,gap,gap/2,gap,0);
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        dialog.show();
        input.requestFocus();
        input.selectAll();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String stem=input.getText().toString().trim();
            newName=stem+suffix;
            if(stem.isEmpty() || stem.endsWith(".") || stem.matches(".*[\\\\/:*?\"<>|\\p{Cntrl}].*")
                    || newName.getBytes(StandardCharsets.UTF_8).length>255) {
                input.setError("사용할 수 없는 이름입니다.");
            } else if(item.name.equals(newName)) {
                dialog.cancel();
            } else if(library.duplicate(item,newName)) {
                input.setError("이미 같은 이름이 있습니다.");
            } else {
                dialog.dismiss();
                authorize();
            }
        });
    }

    private void authorize() {
        try {
            if(target.uri==null) {
                Uri initial=DocumentsContract.buildDocumentUri(STORAGE,target.documentId);
                pick(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE),initial,TREE);
            } else if(!MediaStore.AUTHORITY.equals(target.uri.getAuthority())) {
                if(!DocumentsContract.isDocumentUri(owner,target.uri)) {
                    finish("이 제공업체의 파일은 변경할 수 없습니다",false);
                    return;
                }
                message("같은 동영상을 선택해 변경을 허용해 주세요");
                pick(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("video/*")
                        .addCategory(Intent.CATEGORY_OPENABLE),target.uri,DOCUMENT);
            } else if(Build.VERSION.SDK_INT>=30) {
                // createDeleteRequest performs the deletion itself on approval.
                consent(deleting?MediaStore.createDeleteRequest(resolver,Collections.singleton(target.uri))
                        :MediaStore.createWriteRequest(resolver,Collections.singleton(target.uri)));
            } else if(Build.VERSION.SDK_INT<29 && owner.checkSelfPermission(WRITE)!=PackageManager.PERMISSION_GRANTED) {
                owner.requestPermissions(new String[]{WRITE},LEGACY_WRITE);
            } else {
                changeMedia(false);
            }
        } catch(RuntimeException e) {failure();}
    }

    private void pick(Intent intent,Uri initial,int request) {
        intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI,initial);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        owner.startActivityForResult(intent,request);
    }

    private void consent(PendingIntent grant) {
        if(owner.isDestroyed())return;
        try {
            owner.startIntentSenderForResult(grant.getIntentSender(),MEDIA_CONSENT,null,0,0,0);
        } catch(IntentSender.SendIntentException | RuntimeException e) {failure();}
    }

    void permissionResult(int request,int[] results) {
        if(request!=LEGACY_WRITE || !busy())return;
        if(results.length>0 && results[0]==PackageManager.PERMISSION_GRANTED)changeMedia(true);
        else cancel();
    }

    void result(int request,int result,Intent data) {
        if(!busy() || (request!=MEDIA_CONSENT && request!=TREE && request!=DOCUMENT))return;
        if(result!=Activity.RESULT_OK) {cancel();return;}
        if(request==MEDIA_CONSENT) {
            if(deleting && Build.VERSION.SDK_INT>=30)success();
            else changeMedia(true);
            return;
        }
        Uri uri=data==null?null:data.getData();
        if(uri==null || (data.getFlags() & Intent.FLAG_GRANT_WRITE_URI_PERMISSION)==0) {
            finish("변경 권한을 받지 못했습니다",false);
            return;
        }
        try {
            if(request==TREE) {
                if(!STORAGE.equals(uri.getAuthority()) || !DocumentsContract.isTreeUri(uri)
                        || !matchesDirectory(target.documentId,DocumentsContract.getTreeDocumentId(uri))) {
                    finish("선택한 폴더가 달라 변경하지 않았습니다",false);
                    return;
                }
                uri=DocumentsContract.buildDocumentUriUsingTree(uri,DocumentsContract.getTreeDocumentId(uri));
            } else if(!uri.equals(target.uri) && !(DocumentsContract.isTreeUri(target.uri)
                    && STORAGE.equals(uri.getAuthority()) && STORAGE.equals(target.uri.getAuthority())
                    && DocumentsContract.getDocumentId(uri).equals(DocumentsContract.getDocumentId(target.uri)))) {
                finish("선택한 동영상이 달라 변경하지 않았습니다",false);
                return;
            }
            changeDocument(uri);
        } catch(RuntimeException e) {failure();}
    }

    static boolean matchesDirectory(String expected,String granted) {
        if(expected==null || granted==null)return false;
        int colon=expected.indexOf(':');
        // A removable volume UUID may differ in case between providers. Paths must match exactly.
        return colon>0 && colon+1<expected.length() && granted.indexOf(':')==colon
                && granted.regionMatches(true,0,expected,0,colon)
                && granted.substring(colon).equals(expected.substring(colon));
    }

    private void changeDocument(Uri uri) {
        worker.execute(()->{
            try {
                Uri updated=null;
                if(deleting) {
                    if(!DocumentsContract.deleteDocument(resolver,uri))throw new IOException();
                } else {
                    updated=DocumentsContract.renameDocument(resolver,uri,newName);
                    if(updated==null)throw new IOException();
                }
                if(target.uri!=null && !DocumentsContract.isTreeUri(target.uri))library.documentChanged(uri,updated);
                owner.runOnUiThread(this::success);
            } catch(IOException | RuntimeException e) {owner.runOnUiThread(this::failure);}
        });
    }

    private void changeMedia(boolean granted) {
        worker.execute(()->{
            try {
                int count;
                if(deleting) count=resolver.delete(target.uri,null,null);
                else {
                    ContentValues values=new ContentValues();
                    values.put(Media.DISPLAY_NAME,newName);
                    if(Build.VERSION.SDK_INT<29)count=renameLegacy(values);
                    else count=resolver.update(target.uri,values,null,null);
                }
                if(count!=1)throw new IOException();
                owner.runOnUiThread(this::success);
            } catch(IOException | RuntimeException e) {
                if(Build.VERSION.SDK_INT==29 && !granted && e instanceof RecoverableSecurityException) {
                    PendingIntent approval=((RecoverableSecurityException)e).getUserAction().getActionIntent();
                    owner.runOnUiThread(()->consent(approval));
                } else owner.runOnUiThread(this::failure);
            }
        });
    }

    private int renameLegacy(ContentValues values) throws IOException {
        if(target.legacyFile==null)throw new IOException();
        File from=new File(target.legacyFile);
        File to=new File(from.getParentFile(),newName);
        if(!from.isFile() || from.getParentFile()==null || to.exists() || !from.renameTo(to))throw new IOException();
        values.put(Media.DATA,to.getAbsolutePath());
        int count=0;
        try {
            count=resolver.update(target.uri,values,null,null);
            return count;
        } finally {
            if(count==0 && !from.exists() && !to.renameTo(from))
                android.media.MediaScannerConnection.scanFile(owner,new String[]{from.getPath(),to.getPath()},null,null);
        }
    }

    private void message(String text) {Toast.makeText(owner,text,Toast.LENGTH_SHORT).show();}
    private void cancel() {finish(null,false);}
    private void success() {
        if(target.uri==null && !deleting) {
            String parent=key.substring(0,key.lastIndexOf('/',key.length()-2)+1);
            owner.moveFolderSort(key,parent+newName+"/");
        }
        finish(deleting?"삭제했습니다":"이름을 변경했습니다",deleting);
    }
    private void failure() {finish("변경할 수 없습니다. 파일과 저장소 권한을 확인해 주세요.",false);}
    private void finish(String text,boolean deleted) {
        target=null;
        if(owner.isDestroyed() || owner.isFinishing())return;
        if(text!=null)message(text);
        refresh.accept(deleted?key:null);
    }
}
