package kr.lumi.player;

import android.content.SharedPreferences;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.List;

/** Shared settings for the Android controls and bundled WebView. */
final class Controls {
    private Controls() {}

    static final int[] INTERVALS={5,10,15,30,60};
    enum Gesture {
        TAP("tapAction","양쪽 한 번 누르기","seek"),
        DOUBLE("doubleAction","두 번 누르기","toggle"),
        HOLD("holdAction","길게 누르기","boost");

        final String key,title,fallback;
        final List<String> choices;
        Gesture(String key,String title,String fallback) {
            this.key=key;
            this.title=title;
            this.fallback=fallback;
            choices="boost".equals(fallback)?Arrays.asList("seek","toggle","boost","off"):
                    Arrays.asList("seek","toggle","off");
        }

        boolean accepts(Object value) {
            return value instanceof String && choices.contains(value);
        }

        String setting(SharedPreferences prefs) {
            String value=prefs.getString(key,fallback);
            return accepts(value)?value:fallback;
        }

        String action(SharedPreferences prefs,float x,boolean locked) {
            if(locked)return "off";
            // The middle third always provides access to the playback controls.
            if(this==TAP && x>=1f/3 && x<=2f/3)return "controls";
            return setting(prefs);
        }
    }

    private static boolean interval(double value) {
        for(int seconds:INTERVALS)if(value==seconds)return true;
        return false;
    }

    static int seekSeconds(SharedPreferences prefs) {
        int seconds=prefs.getInt("seekSeconds",10);
        return interval(seconds)?seconds:10;
    }

    static int seekTarget(SharedPreferences prefs,int position,int duration,float x) {
        long target=position+(x<.5f?-1000L:1000L)*seekSeconds(prefs);
        return (int)Math.max(0,Math.min(target,duration));
    }

    // Native and WebView settings expose the same quarter-step presets.
    private static boolean speed(double value) {return value>=.25 && value<=4 && value*4==(int)(value*4);}
    static float defaultSpeed(SharedPreferences prefs) {
        float value=prefs.getFloat("defaultSpeed",1f);
        return speed(value)?value:1f;
    }

    static boolean autoPip(SharedPreferences prefs) {return prefs.getBoolean("autoPip",false);}

    static void read(SharedPreferences prefs,JSONObject data) throws JSONException {
        for(Gesture gesture:Gesture.values())data.put(gesture.key,gesture.setting(prefs));
        data.put("seekSeconds",seekSeconds(prefs));
        data.put("defaultSpeed",defaultSpeed(prefs));
        data.put("autoPip",autoPip(prefs));
    }

    // Ignore missing or invalid fields so a partial update preserves the user's other choices.
    static void save(SharedPreferences prefs,JSONObject data) {
        SharedPreferences.Editor edit=prefs.edit();
        for(Gesture gesture:Gesture.values()) {
            Object value=data.opt(gesture.key);
            if(gesture.accepts(value))edit.putString(gesture.key,(String)value);
        }
        if(data.opt("seekSeconds") instanceof Number seconds && interval(seconds.doubleValue()))
            edit.putInt("seekSeconds",seconds.intValue());
        if(data.opt("defaultSpeed") instanceof Number rate && speed(rate.doubleValue()))
            edit.putFloat("defaultSpeed",rate.floatValue());
        if(data.opt("autoPip") instanceof Boolean pip)edit.putBoolean("autoPip",pip);
        edit.apply();
    }

    static void reset(SharedPreferences.Editor edit) {
        for(Gesture gesture:Gesture.values())edit.remove(gesture.key);
        edit.remove("seekSeconds").remove("defaultSpeed").remove("autoPip");
    }
}
