package kr.lumi.player;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** A hint can suggest a visible video, but only an explicit choice can change the restore plan. */
final class RelinkChecks {
    private static JSONObject video(String id,String path,String title,long size) throws Exception {
        return new JSONObject().put("id",id).put("name",title).put("path",path)
                .put("size",size).put("duration",125.25).put("modified",100);
    }

    private static void reject(SharedPreferences prefs,String file,JSONArray rows,Map<String,String> choices)
            throws Exception {
        Map<String,?> original=prefs.getAll();
        try {
            Backup.preview(prefs,rows,new JSONObject(),file,choices);
            throw new AssertionError("Unexpectedly accepted invalid relink");
        } catch(IllegalArgumentException expected) {
            assert original.equals(prefs.getAll());
        }
    }

    public static void main(String[] args) throws Exception {
        if(args.length==0 || !args[0].equals("--json"))return;
        SharedPreferences old=new HistoryChecks().preferences();
        JSONObject web=new JSONObject();
        JSONObject first=video("a","DCIM/","강의.mp4",23511);
        JSONObject exact=video("b","기타/","교재.mp4",54321);
        JSONArray library=new JSONArray().put(first).put(exact).put(video("c","비밀/","추가.mp4",123456));
        old.edit().putBoolean("favorite:a",true).putBoolean("favorite:b",true)
                .putStringSet("bookmarks:a",Set.of("23004")).putInt("position:a",32500)
                .putLong("seen:a",1000).putInt("status:a",PlaybackHistory.IN_PROGRESS).apply();
        assert SavedPlaylists.add(old,"월요일",true,Map.of("a","강의.mp4"))==0;
        String file=Backup.export(old,library,web,Backup.ALL);
        JSONObject data=new JSONObject(file).getJSONObject("data");
        assert !file.contains("강의") && !file.contains("기타") && !file.contains("DCIM");
        assert !file.contains("비밀") && !file.contains("추가") && !file.contains("123456,");
        assert data.getJSONArray("hints").length()==2;
        JSONObject moved=video("z","새 폴더/","강의.mp4",23511);
        JSONArray rows=new JSONArray().put(moved).put(exact)
                .put(video("wrong","다른 폴더/","강의.mp4",5000))
                .put(video("manual","수업/","다른 제목.mp4",9000))
                .put(video("once_temp","임시/","강의.mp4",23511))
                .put(video("folder","부모/","강의.mp4",23511).put("group","폴더"))
                .put(video("dup","중복/","강의.mp4",23511)).put(video("dup","다른/","강의.mp4",23511));
        SharedPreferences target=new HistoryChecks().preferences();
        Backup.Plan plan=Backup.preview(target,rows,web,file);
        assert plan.links.missing.size()==1 && plan.unlinked==4 && plan.added==1;
        BackupLinks.Source source=plan.links.missing.values().iterator().next();
        assert source.favorite && source.marks==1 && source.position==32500 && source.playlist.contains("월요일");
        List<BackupLinks.Candidate> candidates=plan.links.candidates(source,rows);
        assert candidates.size()==3;
        assert candidates.get(0).suggested() && candidates.get(0).path.equals("새 폴더/");
        assert !candidates.get(2).suggested();
        String ref=source.ref,chosen=candidates.get(0).ref;
        String other=new Backup.Catalog(rows).refs.get("b");
        Map<String,String> choice=Map.of(ref,chosen);
        Backup.Plan review=Backup.preview(target,rows,web,file,choice);
        assert review.unlinked==0 && review.added==5 && target.getAll().isEmpty();
        assert review.links.missing.get(ref).selected.equals("강의.mp4");
        // Another record owns this exact match. A stale, duplicate or revoked choice must never commit.
        reject(target,file,rows,Map.of(ref,other));
        reject(target,file,rows,Map.of(other,chosen));
        reject(target,file,new JSONArray().put(moved),Map.of(ref,chosen,other,chosen));
        reject(target,file,new JSONArray().put(exact),choice);
        reject(target,file,new JSONArray().put(first).put(moved),choice);
        reject(target,file,new JSONArray().put(video("z","새 폴더/","강의.mp4",23512)),choice);
        for(int v=1;v<=2;v++) {
            JSONObject previous=new JSONObject(data.toString());
            previous.remove("hints");
            String legacy=BackupChecks.envelope(previous,v);
            Backup.Plan before=Backup.preview(target,rows,web,legacy);
            var entry=before.links.missing.get(ref);
            assert before.links.candidates(entry,rows).stream().noneMatch(BackupLinks.Candidate::suggested);
            assert Backup.preview(target,rows,web,legacy,choice).added==5;
        }
        JSONObject bad=new JSONObject(data.toString());
        bad.getJSONArray("hints").getJSONArray(0).put(1,"raw file name");
        reject(target,BackupChecks.envelope(bad,3),rows,Map.of());
        bad=new JSONObject(data.toString());
        bad.getJSONArray("hints").put(1,bad.getJSONArray("hints").get(0));
        reject(target,BackupChecks.envelope(bad,3),rows,Map.of());
        assert target.getAll().isEmpty();
        SharedPreferences.Editor edit=target.edit();
        review.apply(edit);
        assert edit.commit();
        assert target.getBoolean("favorite:z",false) && !target.contains("favorite:wrong");
        assert Bookmarks.read(target,"z").entries.containsKey(23004);
        assert PlaybackHistory.position(target,"z")==32500;
        assert SavedPlaylists.read(target).get(0).titles.keySet().equals(Set.of("z"));
        assert Backup.preview(target,rows,web,file,choice).added==0;
        System.out.println("Relinking passed for v1/v2/v3, scoped suggestions, review, revocation and replay.");
    }
}
