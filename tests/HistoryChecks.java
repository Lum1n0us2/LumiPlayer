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

    SharedPreferences preferences() {
        return (SharedPreferences)Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{SharedPreferences.class},(proxy,method,args)->switch(method.getName()) {
                    case "contains" -> disk.containsKey(args[0]);
                    case "getAll" -> new HashMap<>(disk);
                    case "getInt","getBoolean","getLong","getFloat","getString","getStringSet" -> disk.getOrDefault(args[0],args[1]);
                    case "edit" -> editor();
                    default -> throw new AssertionError(method.getName());
                });
    }

    private SharedPreferences.Editor editor() {
        Map<String,Object> changes=new HashMap<>();
        return (SharedPreferences.Editor)Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{SharedPreferences.Editor.class},(proxy,method,args)->switch(method.getName()) {
                    case "putInt","putBoolean","putLong","putFloat","putString","putStringSet" -> {changes.put((String)args[0],args[1]);yield proxy;}
                    case "remove" -> {changes.put((String)args[0],null);yield proxy;}
                    case "commit","apply" -> {
                        writes++;
                        changes.forEach((k,v)->{if(v==null)disk.remove(k);else disk.put(k,v);});
                        yield true;
                    }
                    default -> throw new AssertionError(method.getName());
                });
    }

    private void checkFileChanges(SharedPreferences prefs) throws Exception {
        disk.put("bookmarks:d1",Set.of("5678","8000"));
        disk.put("position:d1",12506);
        disk.put("status:d1",2);
        disk.put("aspect:d1",1);
        disk.put("speed:d1",1.25f);
        disk.put("caption:sync:d1",-150);
        disk.put("seen:d1",990L);
        VideoState.move(prefs,"d1","renamed");
        String first=VideoState.changes(prefs);
        VideoState.move(prefs,"renamed","dest");
        VideoState.move(prefs,"dest","m17_1000");
        VideoState.acknowledge(prefs,first);
        String pending=VideoState.changes(preferences());
        assert new org.json.JSONArray(pending).length()==3;
        assert prefs.getStringSet("bookmarks:m17_1000",Set.of()).equals(Set.of("5678","8000"));
        assert PlaybackHistory.position(prefs,"m17_1000")==12506;
        assert PlaybackHistory.status(prefs,"m17_1000")==2;
        assert prefs.getInt("aspect:m17_1000",0)==1;
        assert prefs.getFloat("speed:m17_1000",1)==1.25f;
        assert prefs.getInt("caption:sync:m17_1000",0)==-150;
        assert prefs.getLong("seen:m17_1000",0)==990L;
        for(String id:new String[]{"d1","renamed","dest","copy"}) {
            assert !prefs.contains("bookmarks:"+id);
            assert !prefs.contains("position:"+id);
        }
        VideoState.acknowledge(prefs,pending);
        assert VideoState.changes(prefs).equals("[]");
        VideoState.move(prefs,"m17_1000","");
        assert !prefs.contains("bookmarks:m17_1000") && !prefs.contains("position:m17_1000");
        System.out.println("Rename, verified move, provider indexing and pending WebView state changes passed.");
    }

    private void playlistStart() {
        SharedPreferences prefs=preferences();
        disk.put("position:first",12_345);
        disk.put("seen:first",123L);
        disk.put("status:first",PlaybackHistory.IN_PROGRESS);
        disk.put("webHistoryImported",true);
        var row=PlaybackHistory.Start.DEFAULT;
        var restart=PlaybackHistory.Start.RESTART;
        for(boolean automatic:new boolean[]{false,true}) {
            disk.put("autoResume",automatic);
            Map<String,Object> before=new HashMap<>(disk);
            // Tapping row zero and "play from start" target the same file.
            int selected=row.offset(prefs,"first",0,60);
            assert selected==12_345 && row.ask(prefs,selected)==!automatic;
            int beginning=restart.offset(prefs,"first",12_345,60);
            assert beginning==0 && !restart.ask(prefs,beginning);
            assert PlaybackHistory.Start.RETRY.offset(prefs,"first",beginning,60)==0;
            assert PlaybackHistory.Start.RETRY.offset(prefs,"first",3333,60)==3333;
            assert !PlaybackHistory.Start.RESUME.ask(prefs,selected);
            assert row.offset(prefs,"first",0,12)==0;
            // Cancel or a failed open before first output must preserve the checkpoint.
            assert before.equals(disk) && writes==0;
        }
        System.out.println("Playlist row, explicit restart, retry and cancelled resume checks passed.");
    }

    private void privacy() {
        SharedPreferences prefs=preferences();
        assert PlaybackHistory.save(prefs,PlaybackHistory.recordId("A",false),180_000,false);
        Map<String,Object> recorded=new HashMap<>(disk);
        String privateKey=PlaybackHistory.recordId("A",true);
        assert privateKey==null && PlaybackHistory.recordId("once_B",false)==null;
        assert !PlaybackHistory.save(prefs,privateKey,0,false,true);
        assert !PlaybackHistory.save(prefs,privateKey,480_000,false);
        assert !PlaybackHistory.save(prefs,privateKey,0,true);
        assert recorded.equals(disk) && PlaybackHistory.position(preferences(),"A")==180_000;

        long day=86_400_000L,now=1_800_000_000_000L;
        disk.put("seen:A",now-29*day);
        disk.put("position:B",480_000);
        disk.put("seen:B",now-31*day);
        disk.put("status:B",PlaybackHistory.IN_PROGRESS);
        disk.put("seen:C",now-30*day);
        disk.put("status:C",PlaybackHistory.COMPLETE);
        disk.put("position:legacy",5_000);
        disk.put("seen:legacy",0L);
        disk.put("seen:future",now+day);
        disk.put("bookmarks:B",Set.of("1400"));
        disk.put("favorite:B",true);
        disk.put("speed:B",1.25f);
        disk.put("savedPlaylists","keep");
        Map<String,Object> retained=new HashMap<>(disk);
        int before=writes;
        assert PlaybackHistory.prune(prefs,0,now)==0 && PlaybackHistory.prune(prefs,1,now)==0;
        assert PlaybackHistory.prune(prefs,90,now)==0 && retained.equals(disk) && writes==before;
        for(String key:new String[]{"position:B","seen:B","status:B","seen:C","status:C"})retained.remove(key);
        assert PlaybackHistory.prune(prefs,30,now)==2 && writes==before+1 && retained.equals(disk);
        assert PlaybackHistory.prune(prefs,30,now)==0 && writes==before+1;
        assert PlaybackHistory.prune(prefs,7,now)==1 && PlaybackHistory.position(prefs,"A")==0;
        System.out.println("Private playback isolation and date-based retention passed.");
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
        long dismissedAt=prefs.getLong("seen:A",0);
        assert PlaybackHistory.save(prefs,"A",600_321,false,true);
        assert prefs.getLong("seen:A",0)!=dismissedAt && PlaybackHistory.position(prefs,"A")==600_321;
        disk.put("speed:A",1.5f);
        disk.put("caption:sync:A",-300);
        disk.put("audio:sync:A",800);
        disk.put("savedPlaylists","preserve");
        Map<String,Object> retained=new HashMap<>(disk);
        for(String key:new String[]{"seen:A","position:A","status:A"})retained.remove(key);
        assert !PlaybackHistory.clear(prefs,null) && !PlaybackHistory.clear(prefs,"");
        assert !PlaybackHistory.clear(prefs,"once_A") && !PlaybackHistory.clear(prefs,"A:B");
        assert PlaybackHistory.clear(prefs,"A") && disk.equals(retained);
        assert PlaybackHistory.position(prefs,"A")==0 && PlaybackHistory.status(prefs,"A")==1;
        if(json) {
            assert PlaybackHistory.importWeb(prefs,"{\"A\":{\"position\":30,\"seen\":150}}");
            JSONObject snapshot=new JSONObject(PlaybackHistory.snapshot(prefs));
            assert !snapshot.has("A") && snapshot.getJSONObject("D").getDouble("position")==25.075;
        }
        System.out.println("Replay at the same offset and per-video history deletion passed.");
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
        if(json)checkFileChanges(prefs);
        System.out.println("Resume offsets, duplicate checkpoints, upgrade, bookmarks, clearing and error recovery passed.");
    }

    public static void main(String[] args) throws Exception {
        new HistoryChecks().playlistStart();
        new HistoryChecks().privacy();
        new HistoryChecks().check(args.length>0 && args[0].equals("--json"));
    }
}
