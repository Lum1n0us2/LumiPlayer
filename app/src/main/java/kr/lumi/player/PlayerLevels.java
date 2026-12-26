package kr.lumi.player;

import android.app.Activity;
import android.media.AudioManager;
import android.os.Build;
import android.provider.Settings;
import android.view.Window;
import android.view.WindowManager;

/** One gesture uses one starting level, regardless of the number of motion events. */
final class PlayerLevels {
    private static final int MUSIC=AudioManager.STREAM_MUSIC;
    private final Window window;
    private final AudioManager audio;
    private final float priorBrightness;
    private float brightness=-1;
    private double start;
    private int lastStep;

    PlayerLevels(Activity activity) {
        window=activity.getWindow();
        audio=activity.getSystemService(AudioManager.class);
        priorBrightness=window.getAttributes().screenBrightness;
    }

    static double level(double initial,double distance) {
        // Crossing 60% of the viewport spans the entire range.
        return Math.max(0,Math.min(1,initial+distance/.6));
    }

    int adjust(boolean volume,double distance,boolean first) {
        if(volume)return adjustVolume(distance,first);
        if(first) {
            start=window.getAttributes().screenBrightness;
            if(start<0)start=Settings.System.getInt(window.getContext().getContentResolver(),
                    Settings.System.SCREEN_BRIGHTNESS,128)/255d;
        }
        int percent=Math.max(1,(int)Math.round(level(start,distance)*100));
        brightness=percent/100f;
        applyBrightness(true);
        return percent;
    }

    // The override belongs to the player window. Never write the system brightness setting.
    void applyBrightness(boolean active) {
        if(brightness<0)return;
        WindowManager.LayoutParams attrs=window.getAttributes();
        float value=active?brightness:priorBrightness;
        if(attrs.screenBrightness==value)return;
        attrs.screenBrightness=value;
        window.setAttributes(attrs);
    }

    private int adjustVolume(double distance,boolean first) {
        int min=Build.VERSION.SDK_INT>=28?audio.getStreamMinVolume(MUSIC):0;
        int range=audio.getStreamMaxVolume(MUSIC)-min;
        if(range<=0 || audio.isVolumeFixed())return -1;
        if(first) {
            lastStep=audio.getStreamVolume(MUSIC);
            start=(lastStep-min)/(double)range;
        }
        int step=min+(int)Math.round(level(start,distance)*range);
        if(step!=lastStep) {
            try {
                audio.setStreamVolume(MUSIC,step,0);
            } catch(SecurityException denied) {
                return -1;
            }
            lastStep=step;
        }
        // Devices can limit the actual volume, for example when using headphones.
        return Math.round(100f*(audio.getStreamVolume(MUSIC)-min)/range);
    }
}
