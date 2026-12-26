package kr.lumi.player;

import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** F4. Use an Android-compatible org.json JAR before android.jar on the host JVM. */
final class BackupChecks {
    private static JSONObject video(String id,String path,long bytes) throws Exception {
        return new JSONObject().put("id",id).put("path",path).put("name","같은영상.mp4")
                .put("size",bytes).put("duration",200.75).put("modified",13000)
                .put("thumb","content://provider/grant").put("uri","content://provider/movie");
    }

    private static JSONObject web() throws Exception {
        return new JSONObject().put("preferences",new JSONObject()).put("video-state",new JSONObject());
    }

    private static void merge(JSONObject target,JSONObject changes) throws Exception {
        for(String section:List.of("preferences","video-state")) {
            JSONObject fields=changes.getJSONObject(section);
            for(Iterator<String> keys=fields.keys();keys.hasNext();) {
                String key=keys.next();
                if(section.equals("preferences"))target.getJSONObject(section).put(key,fields.get(key));
                else {
                    JSONObject old=target.getJSONObject(section).optJSONObject(key);
                    if(old==null)old=new JSONObject();
                    target.getJSONObject(section).put(key,old.put("favorite",true));
                }
            }
        }
    }

    private static void reject(SharedPreferences target,JSONArray library,JSONObject web,String text) throws Exception {
        Map<String,?> before=target.getAll();
        String untouched=web.toString();
        boolean failed=false;
        try {Backup.preview(target,library,web,text);}
        catch(IllegalArgumentException | org.json.JSONException invalid) {failed=true;}
        assert failed && before.equals(target.getAll()) && untouched.equals(web.toString());
    }

    // Verify schema checks independently of the accidental-corruption checksum.
    private static String envelope(JSONObject data) throws Exception {
        return envelope(data,3);
    }

    static String envelope(JSONObject data,int version) throws Exception {
        String payload=version==1?data.toString():version+"\n"+data;
        byte[] sha=MessageDigest.getInstance("SHA-256").digest(payload.getBytes(StandardCharsets.UTF_8));
        StringBuilder digest=new StringBuilder();
        for(byte b:sha)digest.append(String.format("%02x",b&255));
        return new JSONObject().put("format","LumiPlayer").put("version",version)
                .put("data",data).put("sha256",digest.toString()).toString();
    }

    public static void main(String[] args) throws Exception {
        if(args.length==0 || !args[0].equals("--json")) {
            System.out.println("Use --json with the host Android JSON implementation for F4.");
            return;
        }
        SharedPreferences source=new HistoryChecks().preferences();
        JSONArray rows=new JSONArray().put(video("A","DCIM/Trip/",600)).put(video("B","Movies/Trip/",600))
                .put(video("once_temp","Private/",123));
        source.edit().putBoolean("appLock",true).putBoolean("showHidden",true).putBoolean("nomedia",false)
                .putString("ownedCaptionGrants","content://grant").putString("folderOptions","Private")
                .putInt("retentionDays",90).putString("caption:uri:A","content://captions")
                .putInt("theme",3).putBoolean("autoResume",true).putString("doubleAction","seek")
                .putInt("seekSeconds",60).putFloat("defaultSpeed",1.75f)
                .putInt("caption:size",29).putInt("caption:font",3).putString("caption:language","en")
                .putStringSet("bookmarks:A",Set.of("0","1000")).putStringSet("bookmarks:B",Set.of("2000"))
                .putStringSet("bookmarks:unknown",Set.of("6666"))
                .putInt("position:A",41111).putLong("seen:A",1700000000000L).putInt("status:A",2)
                .putLong("seen:B",1700000000010L).putInt("status:B",3)
                .putInt("position:unknown",7777).putInt("position:once_temp",8888).apply();
        LinkedHashMap<String,String> members=new LinkedHashMap<>();
        members.put("A","old title");
        members.put("B","old title 2");
        members.put("unknown","hidden title");
        assert SavedPlaylists.add(source,"Trip",true,members)==0;
        assert SavedPlaylists.add(source,"Private",true,Map.of("unknown","hidden title"))==0;
        JSONObject original=web();
        original.getJSONObject("preferences").put("showHidden",true).put("folderSort","Private")
                .put("videoModes","Private").put("showBanner",false).put("list",true)
                .put("playerShortcuts",new JSONArray().put("captions").put("lock"))
                .put("display",new JSONObject().put("columns",5).put("nameLines",2).put("private","Private"));
        for(String id:List.of("A","B","unknown","once_temp"))
            original.getJSONObject("video-state").put(id,new JSONObject().put("favorite",true)
                    .put("position",9999).put("bannerDismissedAt",123456));
        String[] sections={"settings","favorites","bookmarks","playlists","history"};
        for(int mask=1;mask<=Backup.ALL;mask++) {
            String text=Backup.export(source,rows,original,mask);
            JSONObject data=new JSONObject(text).getJSONObject("data");
            for(int i=0;i<sections.length;i++)assert data.has(sections[i])==((mask&(1<<i))!=0);
            for(String secret:List.of("provider","grant","content:","같은영상","DCIM","Movies","Private","unknown",
                    "appLock","retention","nomedia","showHidden","title","7777,","8888,","bannerDismissedAt"))
                assert !text.contains(secret):secret;
            if((mask&Backup.HISTORY)==0)assert !text.contains("17000000000") && !text.contains("41111,");
            assert Backup.preview(source,rows,original,text).mask==mask;
        }
        String text=Backup.export(source,rows,original,Backup.ALL);
        SharedPreferences target=new HistoryChecks().preferences();
        target.edit().putBoolean("appLock",true).putInt("retentionDays",7).putInt("theme",1)
                .putLong("seen:B",1800000000000L).putInt("position:B",43000).putInt("status:B",2)
                .putStringSet("bookmarks:A",Set.of("1000","5555")).apply();
        assert SavedPlaylists.add(target,"trip",true,Map.of("A","kept"))==0;
        JSONObject current=web();
        current.getJSONObject("preferences").put("display",new JSONObject().put("spacing","tight"));
        current.getJSONObject("video-state").put("A",new JSONObject().put("favorite",true));
        Map<String,?> before=target.getAll();
        String unchanged=current.toString();
        Backup.Plan first=Backup.preview(target,rows,current,text);
        assert first.added==17 && first.duplicates==4 && first.unlinked==0:first.added+" / "+first.duplicates;
        assert first.web.getJSONObject("video-state").length()==1;
        assert first.web.getJSONObject("video-state").getJSONObject("B").length()==1;
        SharedPreferences.Editor edit=target.edit();
        first.apply(edit);
        assert before.equals(target.getAll()) && current.toString().equals(unchanged);
        assert edit.commit();
        merge(current,first.web);
        assert target.getBoolean("appLock",false) && target.getInt("retentionDays",0)==7;
        assert target.getInt("theme",0)==3 && target.getFloat("defaultSpeed",0)==1.75f;
        assert target.getInt("caption:size",0)==29 && target.getString("caption:language","").equals("en");
        assert target.getInt("position:A",0)==41111 && target.getInt("position:B",0)==43000;
        assert target.getStringSet("bookmarks:A",Set.of()).equals(Set.of("0","1000","5555"));
        assert current.getJSONObject("preferences").getJSONObject("display").getString("spacing").equals("tight");
        assert current.getJSONObject("preferences").getJSONObject("display").getInt("columns")==5;
        List<SavedPlaylists.Playlist> lists=SavedPlaylists.read(target);
        assert lists.size()==1 && lists.get(0).playable(id->true).equals(List.of("A","B"));
        assert lists.get(0).titles.get("B").equals("같은영상.mp4");
        Backup.Plan second=Backup.preview(target,rows,current,text);
        assert second.added==0 && second.duplicates==21 && second.unlinked==0;
        assert second.web.toString().equals(web().toString());
        Map<String,?> restored=target.getAll();
        edit=target.edit();
        second.apply(edit);
        assert edit.commit() && target.getAll().equals(restored);
        String items=Backup.export(source,rows,original,Backup.ALL^Backup.SETTINGS);
        for(JSONArray changed:List.of(new JSONArray(),new JSONArray().put(video("A","Movies/Trip/",600)),
                new JSONArray().put(video("A","DCIM/Trip/",620)),new JSONArray().put(video("C","DCIM/Trip/",600)),
                new JSONArray().put(rows.get(0)).put(rows.get(0)))) {
            Backup.Plan unlinked=Backup.preview(target,changed,current,items);
            assert unlinked.added==0 && unlinked.duplicates==0 && unlinked.unlinked==9;
        }
        for(String broken:List.of("{}",text.substring(0,text.length()-1),text+"x",
                text.replace("LumiPlayer","Other"),text.replace("\"version\":3","\"version\":4"),
                text.replace("41111","41112"),"[".repeat(1000)))
            reject(target,rows,current,broken);
        for(String key:List.of("appLock","showHidden","caption:uri:A","folderOptions","retentionDays","history")) {
            JSONObject data=new JSONObject(text).getJSONObject("data");
            data.getJSONObject("settings").put(key,true);
            reject(target,rows,current,envelope(data));
        }
        JSONObject malformed=new JSONObject(text).getJSONObject("data");
        malformed.getJSONArray("history").getJSONArray(1).put(1,-1);
        reject(target,rows,current,envelope(malformed));
        malformed=new JSONObject(text).getJSONObject("data");
        malformed.getJSONObject("settings").getJSONObject("display").put("columns",12);
        reject(target,rows,current,envelope(malformed));
        // SharedPreferences.commit may fail after the memory update. Only restore
        // the keys written by this plan, preserving subsequent unrelated changes.
        target.edit().putBoolean("unrelated",true).apply();
        edit=target.edit();
        first.rollback(edit,before);
        assert target.getInt("theme",0)==3;
        assert edit.commit();
        assert target.getBoolean("unrelated",false);
        target.edit().remove("unrelated").apply();
        assert target.getAll().equals(before);
        SavedPlaylists.remove(source,"Trip","A");
        SavedPlaylists.remove(source,"Trip","B");
        SavedPlaylists.remove(source,"Trip","unknown");
        String emptyList=Backup.export(source,rows,original,Backup.PLAYLISTS);
        SharedPreferences fresh=new HistoryChecks().preferences();
        Backup.Plan empty=Backup.preview(fresh,rows,current,emptyList);
        assert empty.added==1 && !emptyList.contains("Private");
        edit=fresh.edit();
        empty.apply(edit);
        assert edit.commit() && SavedPlaylists.read(fresh).get(0).titles.isEmpty();
        assert Backup.preview(fresh,rows,current,emptyList).duplicates==1;
        System.out.println("F4 passed: 31 scopes, privacy, staging, same names, idempotence, corruption and rollback.");
    }
}
