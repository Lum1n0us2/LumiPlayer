package kr.lumi.player;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executor;

/** Each transfer uses a fresh document picker. No tree, path or durable grant is stored. */
final class BackupDialogs {
    private static final int CREATE=71,OPEN=72;
    private static final String[] LABELS={"설정","즐겨찾기","북마크(이름·메모 포함)","재생목록","재생 기록 포함에 동의합니다"};
    private final MainActivity owner;
    private final SharedPreferences options;
    private final Executor worker;
    private final RestorePicker picker;
    private int generation;
    private String output;
    private boolean opening,busy;
    private JSONObject web;
    private AlertDialog progress;

    BackupDialogs(MainActivity owner,SharedPreferences options,Executor worker) {
        this.owner=owner;
        this.options=options;
        this.worker=worker;
        picker=new RestorePicker(owner);
    }

    void pause() {
        generation++;
        picker.dismiss();
    }

    private void message(String text) {
        Toast.makeText(owner,text,Toast.LENGTH_LONG).show();
    }
    private void working(String text) {
        busy=true;
        progress=new AlertDialog.Builder(owner).setMessage(text).setCancelable(false).show();
    }
    private void done() {
        busy=false;
        if(progress!=null)progress.dismiss();
        progress=null;
    }
    private void deliver(Runnable next) {
        owner.runOnUiThread(()->owner.whenActive(()->{done();next.run();}));
    }

    void start(boolean exporting,String state) {
        if(busy || opening || output!=null)return;
        try {web=new JSONObject(state);}
        catch(Exception e){message("설정과 즐겨찾기를 확인할 수 없습니다.");return;}
        if(!exporting){pick(false);return;}
        boolean[] selected={true,true,true,true,false};
        new AlertDialog.Builder(owner).setTitle("백업할 항목")
                .setMultiChoiceItems(LABELS,selected,(d,i,checked)->selected[i]=checked)
                .setNegativeButton("취소",null)
                .setPositiveButton("포함 항목 확인",(d,which)->{
                    int mask=0;
                    for(int i=0;i<selected.length;i++)if(selected[i])mask|=1<<i;
                    if(mask==0){message("백업할 항목을 선택해 주세요.");return;}
                    confirmExport(mask);
                }).show();
    }
    private static String summary(int mask) {
        StringBuilder labels=new StringBuilder();
        for(int i=0;i<LABELS.length;i++)if((mask & (1<<i))!=0) {
            if(labels.length()>0)labels.append(", ");
            labels.append(i==4?"재생 기록":LABELS[i]);
        }
        return labels.toString();
    }
    private void confirmExport(int mask) {
        new AlertDialog.Builder(owner).setTitle("백업 내용 확인")
                .setMessage(summary(mask)+(mask==Backup.SETTINGS?"":
                        "\n\n현재 목록에 있는 영상만 포함합니다. 나중에 영상을 찾을 수 있도록 파일명 해시, 크기와 길이를 저장합니다.")
                        +"\n\n영상 원본, 파일 경로, 인증 정보와 접근 권한은 제외됩니다. 암호화되지 않은 JSON 파일이므로 안전한 위치를 선택하세요.")
                .setNegativeButton("취소",null)
                .setPositiveButton("저장 위치 선택",(d,i)->{
                    working("백업을 준비하고 있습니다.");
                    worker.execute(()->{
                        try {
                            String text=Backup.export(options,owner.backupRows(),web,mask);
                            deliver(()->{output=text;pick(true);});
                        } catch(Exception e){deliver(()->message("백업을 만들 수 없습니다. 항목 수와 용량을 확인해 주세요."));}
                    });
                }).show();
    }
    private void pick(boolean create) {
        opening=!create;
        Intent intent=new Intent(create?Intent.ACTION_CREATE_DOCUMENT:Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType(create?"application/json":"*/*");
        if(create)intent.putExtra(Intent.EXTRA_TITLE,"LumiPlayer-"+System.currentTimeMillis()+".json");
        try {owner.startActivityForResult(intent,create?CREATE:OPEN);}
        catch(RuntimeException e){output=null;opening=false;message("파일 선택기를 열 수 없습니다.");}
    }
    boolean result(int request,int result,Intent data) {
        if(request!=CREATE && request!=OPEN)return false;
        boolean expected=request==CREATE?output!=null:opening;
        String text=output;
        output=null;
        opening=false;
        if(!expected || result!=Activity.RESULT_OK || data==null)return true;
        Uri uri=data.getData();
        if(uri==null || !"content".equals(uri.getScheme())){message("지원하지 않는 파일 위치입니다.");return true;}
        if(request==CREATE) {
            working("백업을 저장하고 있습니다.");
            worker.execute(()->{
                try {
                    try(OutputStream out=owner.getContentResolver().openOutputStream(uri,"wt")) {
                        if(out==null)throw new IOException();
                        out.write(text.getBytes(StandardCharsets.UTF_8));
                    }
                    deliver(()->message("선택한 위치에 백업을 저장했습니다."));
                } catch(Exception e){deliver(()->message("저장하지 못했습니다. 권한과 저장 공간을 확인해 주세요."));}
            });
        } else {
            working("백업을 확인하고 있습니다.");
            worker.execute(()->{
                try {
                    String file=read(uri);
                    Backup.Plan plan=Backup.preview(options,owner.backupRows(),web,file);
                    deliver(()->preview(file,plan));
                } catch(Exception e){deliver(()->message("백업을 읽을 수 없거나 형식 또는 버전이 올바르지 않습니다. 변경한 항목이 없습니다."));}
            });
        }
        return true;
    }

    private String read(Uri uri) throws IOException {
        try(InputStream input=owner.getContentResolver().openInputStream(uri)) {
            if(input==null)throw new IOException();
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();
            byte[] buffer=new byte[16384];
            for(int n;(n=input.read(buffer))!=-1;) {
                if(n==0 || bytes.size()+n>Backup.MAX_BYTES)throw new IOException();
                bytes.write(buffer,0,n);
            }
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
        }
    }
    private void preview(String file,Backup.Plan plan) {
        int linked=plan.links.chosen.size(),remaining=plan.links.missing.size()-linked;
        String status=linked==0?"":"\n직접 연결한 영상 "+linked+"개";
        if(remaining>0)status+="\n\n영상 "+remaining+"개를 찾지 못했습니다. ‘영상 연결’에서 직접 선택하거나 해당 기록을 건너뛸 수 있습니다.";
        AlertDialog.Builder dialog=new AlertDialog.Builder(owner).setTitle("복원 미리보기")
                .setMessage(summary(plan.mask)+"\n\n추가 "+plan.added+"건  ·  중복 "+plan.duplicates+"건  ·  미연결 "+plan.unlinked+"건"
                        +status+"\n\n기존 항목과 병합합니다. 변경되는 설정도 추가 건수에 포함됩니다.")
                .setNegativeButton(plan.added==0?"닫기":"취소",null);
        if(!plan.links.missing.isEmpty()) {
            dialog.setNeutralButton(remaining>0?"영상 연결":"연결 검토",(d,i)->sources(file,plan));
        }
        if(plan.added>0)dialog.setPositiveButton("복원",(d,i)->{
            int started=generation;
            working("백업을 병합하고 있습니다.");
            worker.execute(()->{
                try {
                    Backup.Plan current=Backup.preview(options,owner.backupRows(),web,file,plan.links.chosen);
                    boolean same=plan.links.missing.keySet().equals(current.links.missing.keySet())
                            && plan.added==current.added && plan.duplicates==current.duplicates
                            && plan.unlinked==current.unlinked;
                    owner.runOnUiThread(()->owner.whenActive(()->{
                        if(started==generation && same)stage(current);
                        else {done();preview(file,current);}
                    }));
                } catch(Exception e){deliver(()->message("복원을 취소했습니다. 백업과 현재 목록을 다시 확인하세요."));}
            });
        });
        dialog.show();
    }
    private void sources(String file,Backup.Plan plan) {
        picker.sources(plan.links.missing.values(),source->{
            int started=generation;
            working("현재 목록에서 연결할 영상을 찾고 있습니다.");
            worker.execute(()->{
                try {
                    var choices=plan.links.candidates(source,owner.backupRows());
                    deliver(()->{
                        if(generation!=started){preview(file,plan);return;}
                        picker.candidates(source,choices,ref->{
                            Map<String,String> next=new HashMap<>(plan.links.chosen);
                            if(ref==null)next.remove(source.ref);
                            else next.put(source.ref,ref);
                            review(file,next);
                        },()->sources(file,plan));
                    });
                } catch(Exception e){deliver(()->message("영상 목록을 다시 확인하세요. 변경한 항목이 없습니다."));}
            });
        },()->preview(file,plan));
    }
    private void review(String file,Map<String,String> choices) {
        working("선택한 연결을 확인하고 있습니다.");
        worker.execute(()->{
            try {
                Backup.Plan updated=Backup.preview(options,owner.backupRows(),web,file,choices);
                deliver(()->preview(file,updated));
            } catch(Exception e){deliver(()->message("목록이 변경됐습니다. 백업을 다시 열어 주세요. 변경한 항목이 없습니다."));}
        });
    }

    private String pendingPatch(Backup.Plan plan) throws Exception {
        JSONObject merged=new JSONObject(web.toString());
        for(String key:new String[]{"preferences","video-state"}) {
            JSONObject values=merged.optJSONObject(key);
            if(values==null)merged.put(key,values=new JSONObject());
            JSONObject patch=plan.web.getJSONObject(key);
            java.util.Iterator<String> names=patch.keys();
            while(names.hasNext()) {
                String name=names.next();
                values.put(name,patch.get(name));
            }
        }
        return merged.toString();
    }
    private void stage(Backup.Plan plan) {
        String id=UUID.randomUUID().toString();
        boolean fallback=owner.basicMode();
        owner.stageRestore(id,plan.web,ok->{
            if(!ok){done();message("저장 공간을 확인해 주세요. 복원을 취소했습니다.");return;}
            worker.execute(()->{
                boolean saved;
                synchronized(VideoState.class) {
                    Map<String,?> before=options.getAll();
                    SharedPreferences.Editor edit=options.edit();
                    try {
                        if(fallback)edit.putString("pendingRestore",pendingPatch(plan));
                        plan.apply(edit);
                        saved=edit.putString("lastRestore",id).commit();
                    } catch(Exception failed) {saved=false;}
                    if(!saved) {
                        SharedPreferences.Editor undo=options.edit();
                        plan.rollback(undo,before);
                        if(fallback)undo.putString("pendingRestore",(String)before.get("pendingRestore"));
                        // Reflect rollback in memory immediately. Retry disk persistence asynchronously.
                        undo.putString("lastRestore",(String)before.get("lastRestore")).apply();
                    }
                }
                boolean success=saved;
                deliver(()->{
                    owner.finishRestore(success);
                    message(success?"백업을 병합했습니다.":"복원을 취소하고 이전 상태로 되돌렸습니다.");
                });
            });
        });
    }
}
