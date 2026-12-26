package kr.lumi.player;

import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.text.format.DateUtils;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;
import java.util.function.Consumer;

/** One instance per player surface. Never copy the Activity window or decode a nearby keyframe. */
final class SceneCapture {
    private final MainActivity owner;
    private final PlaybackService service;
    private final VideoSurface surface;
    private final CaptionSession captions;
    private final Handler main=new Handler(Looper.getMainLooper());
    private AlertDialog dialog;
    private boolean closed,copying;
    private int request;

    SceneCapture(MainActivity owner,PlaybackService service,VideoSurface surface,CaptionSession captions) {
        this.owner=owner;
        this.service=service;
        this.surface=surface;
        this.captions=captions;
    }

    void hide() {
        request++;
        if(dialog!=null)dialog.dismiss();
    }
    void close() {closed=true;hide();}
    private boolean active() {return !closed && owner.canCapture();}
    private boolean allowed() {
        return active() && !service.captureProtected() && !service.framePending() && !service.playing()
                && surface.isShown() && surface.getHolder().getSurface().isValid();
    }
    private void message(String text) {
        if(active())Toast.makeText(owner,text,Toast.LENGTH_SHORT).show();
    }
    private void show(AlertDialog value) {
        if(!active())return;
        dialog=value;
        if(service.privatePlayback() || PrivacyGate.enabled(owner))
            value.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        value.show();
    }
    void info() {
        if(!active())return;
        show(new AlertDialog.Builder(owner).setTitle("재생 정보").setMessage(service.playbackInfo())
                .setPositiveButton("닫기",null).create());
    }
    void save() {
        if(!active() || copying || dialog!=null && dialog.isShowing())return;
        if(service.captureProtected()){message("보호된 영상은 장면을 저장할 수 없습니다.");return;}
        if(service.framePending()){message("프레임 이동이 끝나면 다시 시도해 주세요.");return;}
        if(service.playing())service.pause();
        if(service.privatePlayback()) {
            show(new AlertDialog.Builder(owner).setTitle("기록 없이 재생 중입니다")
                    .setMessage("저장한 장면은 재생을 끝내도 갤러리에 남습니다. 장면을 저장할까요?")
                    .setNegativeButton("취소",null).setPositiveButton("계속",(d,i)->prepare()).create());
        } else prepare();
    }
    private void prepare() {
        copy(false,(bitmap,bounds)->{
            if(bitmap==null){message("현재 장면을 가져오지 못했습니다. 잠시 후 다시 시도해 주세요.");return;}
            try {preview(bitmap,bounds);}
            catch(RuntimeException | OutOfMemoryError failed) {
                bitmap.recycle();
                message("장면을 준비할 수 없습니다. 기기의 메모리를 확인해 주세요.");
            }
        });
    }
    void bookmark(Consumer<Bitmap> done) {
        if(service.temporary()){done.accept(null);return;}
        copy(true,(bitmap,bounds)->done.accept(bitmap));
    }

    private interface Result {void accept(Bitmap bitmap,SceneBounds bounds);}
    private void copy(boolean small,Result result) {
        if(copying || !allowed()){result.accept(null,null);return;}
        int revision=++request;
        copying=true;
        SceneImage.copy(surface,small,main,(image,bounds)->{
            copying=false;
            if(image!=null && revision==request && allowed())result.accept(image,bounds);
            else {
                if(image!=null)image.recycle();
                result.accept(null,null);
            }
        });
    }
    private int dp(int n) {return Math.round(n*owner.getResources().getDisplayMetrics().density);}
    private void preview(Bitmap frame,SceneBounds bounds) {
        int at=service.framePosition();
        String stamp=DateUtils.formatElapsedTime(at/1000)+String.format(Locale.ROOT,".%03d",at%1000);
        LinearLayout panel=new LinearLayout(owner);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(22),dp(12),dp(22),0);
        ImageView image=new ImageView(owner);
        image.setBackgroundColor(Color.BLACK);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setContentDescription(stamp+" 장면 미리보기");
        int height=Math.min(dp(220),owner.getResources().getDisplayMetrics().heightPixels/3);
        panel.addView(image,-1,height);
        TextView folder=new TextView(owner);
        folder.setPadding(0,dp(12),0,dp(6));
        folder.setText(owner.getString(R.string.scene_path,SceneGallery.FOLDER,bounds.width,bounds.height));
        panel.addView(folder);
        CheckBox include=new CheckBox(owner);
        include.setText(captions.showing()?"표시 중인 자막 포함":"표시 중인 자막이 없습니다");
        include.setEnabled(captions.showing());
        include.setMinHeight(dp(48));
        panel.addView(include);
        double ratio=Math.min(1,960.0/Math.max(bounds.width,bounds.height));
        Bitmap scaled=Bitmap.createScaledBitmap(frame,Math.max(1,(int)(bounds.width*ratio)),
                Math.max(1,(int)(bounds.height*ratio)),true);
        image.setImageBitmap(scaled);
        Bitmap withText=captions.showing()?scaled.copy(Bitmap.Config.ARGB_8888,true):null;
        if(withText!=null)captions.drawScene(withText,bounds);
        include.setOnCheckedChangeListener((button,checked)->image.setImageBitmap(checked?withText:scaled));
        ScrollView scroll=new ScrollView(owner);
        scroll.addView(panel);
        boolean[] transferred={false};
        AlertDialog value=new AlertDialog.Builder(owner).setTitle("장면 저장  ·  "+stamp).setView(scroll)
                .setNegativeButton("취소",null).setPositiveButton("저장",(d,i)->{
                    if(!allowed() || service.framePosition()!=at) {
                        message("재생 장면이 변경되어 저장을 취소했습니다.");
                        return;
                    }
                    try {
                        if(include.isChecked())captions.drawScene(frame,bounds);
                        transferred[0]=true;
                        image.setImageDrawable(null);
                        owner.saveScene(frame);
                    } catch(RuntimeException | OutOfMemoryError failure) {
                        transferred[0]=false;
                        message("장면을 저장할 수 없습니다.");
                    }
                }).create();
        value.setOnDismissListener(d->{
            if(dialog==value)dialog=null;
            image.setImageDrawable(null);
            if(!transferred[0])frame.recycle();
        });
        show(value);
    }
}
