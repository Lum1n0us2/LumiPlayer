package kr.lumi.player;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

/** Runtime grants for the collection and pre-Android-10 gallery, independent of per-file consent. */
final class MediaAccess {
    private static final int ACCESS=10,WRITE_SCENE=76;
    private static final String READ=Build.VERSION.SDK_INT>=33
            ?Manifest.permission.READ_MEDIA_VIDEO:Manifest.permission.READ_EXTERNAL_STORAGE;
    private static final String LIMITED=Build.VERSION.SDK_INT>=34
            ?Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED:"";
    private final Activity owner;
    private boolean requesting;

    MediaAccess(Activity owner) {this.owner=owner;}

    private boolean granted(String name) {
        return owner.checkSelfPermission(name)==PackageManager.PERMISSION_GRANTED;
    }
    private boolean limited() {return Build.VERSION.SDK_INT>=34 && granted(LIMITED);}
    private boolean asked() {return owner.getPreferences(0).getBoolean("asked",false);}

    boolean requesting() {return requesting;}
    boolean shouldAsk() {return !granted(READ) && !limited() && !asked();}
    String scope() {return granted(READ)?"full":limited()?"limited":"denied";}

    void request() {
        if(requesting)return;
        if(granted(READ) || (asked() && !limited() && !owner.shouldShowRequestPermissionRationale(READ))) {
            owner.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:"+owner.getPackageName())));
            return;
        }
        requesting=true;
        owner.getPreferences(0).edit().putBoolean("asked",true).apply();
        owner.requestPermissions(Build.VERSION.SDK_INT>=34?new String[]{READ,LIMITED}:new String[]{READ},ACCESS);
    }

    boolean readResult(int request) {
        if(request!=ACCESS)return false;
        requesting=false;
        return true;
    }

    boolean canPublish() {return Build.VERSION.SDK_INT>=29 || granted(Manifest.permission.WRITE_EXTERNAL_STORAGE);}
    void requestPublish() {
        owner.requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE},WRITE_SCENE);
    }
    boolean publishResult(int request) {return request==WRITE_SCENE;}
}
