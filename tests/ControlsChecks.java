package kr.lumi.player;

import android.content.SharedPreferences;

import org.json.JSONObject;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;

import static kr.lumi.player.Controls.Gesture.*;

final class ControlsChecks {
    private static SharedPreferences preferences(Map<String,Object> values) {
        return (SharedPreferences)Proxy.newProxyInstance(ControlsChecks.class.getClassLoader(),
                new Class<?>[]{SharedPreferences.class,SharedPreferences.Editor.class},
                (proxy,method,args)->switch(method.getName()) {
                    case "getString","getBoolean","getFloat","getInt" -> values.getOrDefault(args[0],args[1]);
                    case "edit" -> proxy;
                    case "putString","putInt","putFloat","putBoolean" -> {
                        values.put((String)args[0],args[1]);
                        yield proxy;
                    }
                    case "remove" -> {values.remove(args[0]);yield proxy;}
                    case "apply" -> null;
                    default -> throw new AssertionError(method.getName());
                });
    }

    public static void main(String[] args) throws Exception {
        Map<String,Object> stored=new HashMap<>();
        SharedPreferences prefs=preferences(stored);
        assert TAP.action(prefs,.2f,false).equals("seek");
        assert TAP.action(prefs,.5f,false).equals("controls");
        assert DOUBLE.action(prefs,.2f,false).equals("toggle");
        assert HOLD.action(prefs,.5f,false).equals("boost");
        assert !Controls.autoPip(prefs) && Controls.defaultSpeed(prefs)==1f;
        assert Controls.seekSeconds(prefs)==10;
        for(int seconds:new int[]{5,10,15,30,60}) {
            stored.put("seekSeconds",seconds);
            assert Controls.seekTarget(prefs,90_000,200_000,.1f)==90_000-seconds*1000;
            assert Controls.seekTarget(prefs,90_000,200_000,.9f)==90_000+seconds*1000;
        }
        stored.put("seekSeconds",30);
        for(Controls.Gesture gesture:values())
            for(float x:new float[]{.1f,.5f,.9f})assert gesture.action(prefs,x,true).equals("off");
        assert TAP.action(prefs,.9f,false).equals("seek");
        assert Controls.seekTarget(prefs,10_000,120_000,.1f)==0;
        assert Controls.seekTarget(prefs,110_000,120_000,.9f)==120_000;
        assert Controls.seekTarget(prefs,Integer.MAX_VALUE-5,Integer.MAX_VALUE,.9f)==Integer.MAX_VALUE;
        for(Controls.Gesture gesture:values()) {
            stored.put(gesture.key,"off");
            assert gesture.action(prefs,.1f,false).equals("off");
        }
        assert TAP.action(prefs,.5f,false).equals("controls");
        stored.put("tapAction","boost");
        stored.put("doubleAction","boost");
        stored.put("defaultSpeed",Float.NaN);
        stored.put("seekSeconds",11);
        assert TAP.setting(prefs).equals("seek") && DOUBLE.setting(prefs).equals("toggle");
        assert Controls.seekSeconds(prefs)==10 && Controls.defaultSpeed(prefs)==1f;
        if(args.length>0 && args[0].equals("--json"))checkBridge(prefs,stored);
        stored.put("bookmarks:a","preserve");
        SharedPreferences.Editor edit=prefs.edit();
        Controls.reset(edit);
        edit.apply();
        assert stored.equals(Map.of("bookmarks:a","preserve"));
        System.out.println("Gesture defaults, touch lock, seek bounds and controls reset passed.");
    }

    private static void checkBridge(SharedPreferences prefs,Map<String,Object> stored) throws Exception {
        JSONObject input=new JSONObject().put("tapAction","toggle").put("doubleAction","seek")
                .put("holdAction","toggle").put("autoPip",true).put("seekSeconds",30);
        for(int i=1;i<=16;i++) {
            Controls.save(prefs,input.put("defaultSpeed",i*.25));
            assert Controls.defaultSpeed(prefs)==i*.25f;
        }
        Map<String,Object> before=new HashMap<>(stored);
        Controls.save(prefs,new JSONObject().put("tapAction","boost").put("doubleAction","boost")
                .put("holdAction","bad").put("seekSeconds",10.9).put("autoPip","false").put("defaultSpeed",4.1));
        assert stored.equals(before);
        JSONObject result=new JSONObject().put("theme",2);
        Controls.read(prefs,result);
        assert result.getInt("theme")==2 && result.getBoolean("autoPip");
        assert result.getInt("seekSeconds")==30 && result.getDouble("defaultSpeed")==4;
        for(Controls.Gesture gesture:values())assert result.getString(gesture.key).equals(input.getString(gesture.key));
        System.out.println("Partial bridge updates, invalid choices and all 16 speed presets passed.");
    }
}
