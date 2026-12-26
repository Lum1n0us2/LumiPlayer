package kr.lumi.player;

import android.app.Activity;
import android.app.Dialog;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/** Authorization is process-local. A new process never inherits an unlocked session. */
final class PrivacyGate {
    private static final int CREDENTIAL=75;
    private static final LockSession session=new LockSession();
    private final MainActivity owner;
    private final SharedPreferences options;
    private final View content;
    private Dialog shield;
    private CancellationSignal signal;
    private boolean resumed,authenticating,cancelled,privateVideo,credentialAccepted;
    private Boolean requested;

    PrivacyGate(MainActivity owner,SharedPreferences options,View content) {
        this.owner=owner;
        this.options=options;
        this.content=content;
        protect();
        if(locked(owner))content.setVisibility(View.INVISIBLE);
    }
    static boolean enabled(Context context) {
        return context.getSharedPreferences("basicLibrary",0).getBoolean("appLock",false);
    }
    static long remaining(Context context) {
        return enabled(context)?session.remaining(SystemClock.elapsedRealtime()):-1;
    }
    static boolean locked(Context context) {return remaining(context)==0;}

    void privateMode(boolean value) {
        privateVideo=value;
        if(value)protect();
        else afterRedraw();
    }
    private void afterRedraw() {
        // A WebView exit command can be one frame behind the native surface.
        content.postOnAnimation(()->content.postOnAnimation(()->{
            if(resumed && !owner.isDestroyed())protect();
        }));
    }
    private void protect() {
        boolean sensitive=enabled(owner) || privateVideo;
        boolean hide=options.getBoolean("hideRecents",false);
        if(Build.VERSION.SDK_INT>=33)owner.setRecentsScreenshotEnabled(!hide && !sensitive);
        int secure=WindowManager.LayoutParams.FLAG_SECURE;
        owner.getWindow().setFlags(sensitive || (hide && Build.VERSION.SDK_INT<33)?secure:0,secure);
    }
    private void cover() {
        content.setVisibility(View.INVISIBLE);
        if(shield!=null || owner.isFinishing() || owner.isDestroyed())return;
        Dialog dialog=new Dialog(owner,android.R.style.Theme_Material_NoActionBar_Fullscreen);
        dialog.setCancelable(false);
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        LinearLayout panel=new LinearLayout(owner);
        panel.setGravity(Gravity.CENTER);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(0xff101419);
        TextView title=new TextView(owner);
        title.setText(R.string.lock_title);
        title.setTextSize(22);
        title.setTextColor(0xfff3f5fa);
        int pad=(int)(owner.getResources().getDisplayMetrics().density*24);
        title.setPadding(0,0,0,pad);
        panel.addView(title);
        Button retry=new Button(owner);
        retry.setText("잠금 해제");
        retry.setOnClickListener(v->authenticate(null));
        panel.addView(retry);
        Button leave=new Button(owner);
        leave.setText("나가기");
        leave.setOnClickListener(v->owner.moveTaskToBack(true));
        panel.addView(leave);
        dialog.setContentView(panel);
        shield=dialog;
        dialog.show();
    }
    void pause() {
        resumed=false;
        if(!enabled(owner))return;
        session.leave(options.getInt("lockMinutes",0),SystemClock.elapsedRealtime());
        cover();
        owner.lockScheduleChanged();
    }
    void resume() {
        resumed=true;
        afterRedraw();
        if(credentialAccepted) {
            credentialAccepted=false;
            enter();
            return;
        }
        if(locked(owner)) {
            cover();
            owner.lockScheduleChanged();
            if(!cancelled && !authenticating)authenticate(null);
            cancelled=false;
            return;
        }
        enter();
    }
    private void enter() {
        session.authorize();
        if(!resumed)return;
        if(shield!=null){shield.dismiss();shield=null;}
        content.setVisibility(View.VISIBLE);
        owner.lockScheduleChanged();
        owner.resumeContent();
    }
    void destroy() {
        authenticating=false;
        if(signal!=null)signal.cancel();
        if(shield!=null)shield.dismiss();
        if(enabled(owner))session.leave(0,SystemClock.elapsedRealtime());
    }
    void update(String key,int value) {
        if(authenticating)return;
        if("appLock".equals(key) && enabled(owner)!=(value!=0)) {
            authenticate(value!=0);
            return;
        }
        SharedPreferences.Editor edit=options.edit();
        switch(key) {
            case "hideRecents": edit.putBoolean(key,value!=0);break;
            case "lockMinutes": if(value!=0 && value!=1 && value!=5)return;edit.putInt(key,value);break;
            case "historyDays": if(value!=0 && value!=7 && value!=30 && value!=90)return;edit.putInt(key,value);break;
            default:return;
        }
        edit.apply();
        protect();
        owner.privacyChanged();
    }
    @SuppressWarnings("deprecation")
    private void authenticate(Boolean change) {
        if(authenticating || !resumed)return;
        requested=change;
        authenticating=true;
        cancelled=false;
        KeyguardManager device=owner.getSystemService(KeyguardManager.class);
        if(device==null || !device.isDeviceSecure()) {
            Toast.makeText(owner,"먼저 기기에 PIN, 패턴 또는 비밀번호를 설정해 주세요.",Toast.LENGTH_LONG).show();
            complete(false);
            return;
        }
        if(Build.VERSION.SDK_INT>=29) {
            try {
                BiometricPrompt.Builder builder=new BiometricPrompt.Builder(owner).setTitle("LumiPlayer 인증");
                if(Build.VERSION.SDK_INT>=30)builder.setAllowedAuthenticators(
                        BiometricManager.Authenticators.BIOMETRIC_WEAK|BiometricManager.Authenticators.DEVICE_CREDENTIAL);
                else builder.setDeviceCredentialAllowed(true);
                signal=new CancellationSignal();
                builder.build().authenticate(signal,owner.getMainExecutor(),new BiometricPrompt.AuthenticationCallback(){
                    @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result){complete(true);}
                    @Override public void onAuthenticationError(int code,CharSequence message){
                        if(authenticating && resumed && (code==BiometricPrompt.BIOMETRIC_ERROR_HW_UNAVAILABLE
                                || code==BiometricPrompt.BIOMETRIC_ERROR_NO_BIOMETRICS
                                || code==BiometricPrompt.BIOMETRIC_ERROR_HW_NOT_PRESENT
                                || code==BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT
                                || code==BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT_PERMANENT)) {
                            signal=null;
                            confirmDevice(device);
                        } else complete(false);
                    }
                });
                return;
            } catch(RuntimeException unavailable) {signal=null;}
        }
        confirmDevice(device);
    }
    @SuppressWarnings("deprecation")
    private void confirmDevice(KeyguardManager device) {
        Intent intent=device.createConfirmDeviceCredentialIntent("LumiPlayer 인증",null);
        if(intent!=null)try {owner.startActivityForResult(intent,CREDENTIAL);return;}
        catch(RuntimeException unavailable) { /* Remain covered. */ }
        complete(false);
    }
    boolean result(int request,int result) {
        if(request!=CREDENTIAL)return false;
        if(authenticating && signal==null)complete(result==Activity.RESULT_OK);
        return true;
    }
    private void complete(boolean ok) {
        if(!authenticating || owner.isDestroyed() || owner.isFinishing())return;
        authenticating=false;
        // Only a device credential result is delivered before onResume. Ignore
        // a biometric callback racing with Home after the activity was paused.
        if(!resumed && signal!=null)ok=false;
        signal=null;
        if(ok) {
            if(requested!=null)options.edit().putBoolean("appLock",requested).apply();
            protect();
            // A credential Activity returns its result just before our onResume.
            if(!resumed)credentialAccepted=true;
            else enter();
        } else cancelled=true;
        requested=null;
        owner.privacyChanged();
    }
}
