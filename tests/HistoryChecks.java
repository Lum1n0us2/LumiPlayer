package kr.lumi.player;

import android.content.SharedPreferences;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.json.JSONObject;

/** Use the same keys and units written by the two 1.0.1 UIs. */
final class HistoryChecks {
    private final Map<String,Object> disk=new HashMap<>();
    private int writes;

    private SharedPreferences preferences() {
        return (SharedPreferences)Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{SharedPreferences.class},(proxy,method,args)->switch(method.getName()) {
                    case "contains" -> disk.containsKey(args[0]);
                    case "getAll" -> new HashMap<>(disk);
                    case "getInt","getBoolean","getLong" -> disk.getOrDefault(args[0],args[1]);
                    case "edit" -> editor();
                    default -> throw new AssertionError(method.getName());
                });
    }

    private SharedPreferences.Editor editor() {
        Map<String,Object> changes=new HashMap<>();
        return (SharedPreferences.Editor)Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{SharedPreferences.Editor.class},(proxy,method,args)->switch(method.getName()) {
                    case "putInt","putBoolean","putLong" -> {changes.put((String)args[0],args[1]);yield proxy;}
                    case "remove" -> {changes.put((String)args[0],null);yield proxy;}
                    case "commit","apply" -> {
                        writes++;
                        changes.forEach((k,v)->{if(v==null)disk.remove(k);else disk.put(k,v);});
                        yield true;
                    }
                    default -> throw new AssertionError(method.getName());
                });
    }

    private void check(boolean json) throws Exception {
        disk.put("bookmarks:A",Set.of("12345","67890"));
        disk.put("position:A",600_125);
        disk.put("status:B",2);
        disk.put("position:B",0);
        disk.put("status:C",3);
        disk.put("position:C",0);
        SharedPreferences prefs=preferences();
        PlaybackHistory.upgrade(prefs);
        assert PlaybackHistory.status(prefs,"A")==2;
        assert PlaybackHistory.status(prefs,"B")==1;
        assert PlaybackHistory.status(prefs,"C")==3;
        if(json) {
            assert !PlaybackHistory.importWeb(prefs,"bad json");
            assert PlaybackHistory.importWeb(prefs,"{\"A\":{\"position\":19,\"seen\":500},"
                    +"\"B\":{\"position\":0,\"seen\":550},\"D\":{\"position\":25.075,\"seen\":900}}");
            JSONObject snapshot=new JSONObject(PlaybackHistory.snapshot(prefs));
            assert snapshot.getJSONObject("A").getDouble("position")==600.125;
            assert snapshot.getJSONObject("D").getDouble("position")==25.075;
            assert snapshot.getJSONObject("B").getInt("status")==1;
        } else {
            SharedPreferences.Editor edit=prefs.edit();
            PlaybackHistory.merge(prefs,edit,"A",19,500);
            PlaybackHistory.merge(prefs,edit,"B",0,550);
            PlaybackHistory.merge(prefs,edit,"D",25.075,900);
            edit.apply();
        }
        assert PlaybackHistory.resumePoint(600_125,600.125)==0;
        assert PlaybackHistory.resumePoint(600_125,600.126)==600_125;
        assert PlaybackHistory.resumePoint(600_125,0)==600_125;
        assert PlaybackHistory.position(prefs,"A")==600_125;
        assert PlaybackHistory.position(prefs,"D")==25_075;
        assert PlaybackHistory.status(prefs,"B")==1;
        assert PlaybackHistory.status(prefs,"new")==1;
        assert PlaybackHistory.save(prefs,"A",0,false);
        PlaybackHistory.upgrade(preferences());
        assert PlaybackHistory.status(preferences(),"A")==2;
        assert PlaybackHistory.save(prefs,"A",600_321,false);
        int saved=writes;
        assert !PlaybackHistory.save(prefs,"A",600_321,false) && writes==saved;
        assert PlaybackHistory.position(preferences(),"A")==600_321;
        assert PlaybackHistory.save(prefs,"A",605_321,false);
        assert 610_320-PlaybackHistory.position(preferences(),"A")<5000;
        assert PlaybackHistory.save(prefs,"A",620_000,true);
        assert PlaybackHistory.position(prefs,"A")==0 && PlaybackHistory.status(prefs,"A")==3;
        assert PlaybackHistory.position(prefs,"D")==25_075;
        disk.put("resumeAfterInterruption",true);
        BasicLibrary.updateOptions(prefs,false);
        assert !prefs.getBoolean("resumeAfterInterruption",false) && PlaybackHistory.status(prefs,"A")==3;
        BasicLibrary.updateOptions(prefs,true);
        assert disk.get("bookmarks:A").equals(Set.of("12345","67890"));
        assert PlaybackHistory.importWeb(prefs,"{\"A\":{\"position\":15}}");
        assert PlaybackHistory.status(prefs,"A")==1 && PlaybackHistory.position(prefs,"D")==0;
        assert PlaybackIssue.classify(2006,null)==PlaybackIssue.PERMISSION;
        assert PlaybackIssue.classify(2000,new IOException(new SecurityException()))==PlaybackIssue.PERMISSION;
        assert PlaybackIssue.classify(0,new FileNotFoundException())==PlaybackIssue.MISSING;
        assert PlaybackIssue.classify(2000,new IOException())==PlaybackIssue.READ;
        assert PlaybackIssue.classify(3003,null)==PlaybackIssue.FORMAT;
        assert PlaybackIssue.classify(4005,null)==PlaybackIssue.FORMAT;
        assert PlaybackIssue.classify(4003,null)==PlaybackIssue.UNKNOWN;
        assert PlaybackIssue.classify(0,null)==PlaybackIssue.UNKNOWN;
        System.out.println("Resume offsets, duplicate checkpoints, upgrade, bookmarks, clearing and error recovery passed.");
    }

    public static void main(String[] args) throws Exception {
        new HistoryChecks().check(args.length>0 && args[0].equals("--json"));
    }
}
