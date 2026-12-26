package kr.lumi.player;

import android.content.SharedPreferences;
import kr.lumi.player.Bookmarks.Mark;
import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** G4. Use --json with Android-compatible JSON on the host for persistence and backup checks. */
final class BookmarkChecks {
    private static final String TOKEN="2942a62e-d2a9-40bd-a963-3f8ebfd7d745";
    private static final String TITLE="동작 설명", NOTE="먼저 \"시작\"\n천천히 🎬";

    private static void save(Bookmarks marks,SharedPreferences prefs,String id) {
        SharedPreferences.Editor edit=prefs.edit();
        marks.stage(edit,id);
        edit.apply();
    }
    private static void apply(Backup.Plan plan,SharedPreferences prefs) {
        SharedPreferences.Editor edit=prefs.edit();
        plan.apply(edit);
        edit.apply();
    }
    // Recreate the original envelopes, before backups included relinking hints.
    private static String legacy(String text,int version) throws Exception {
        JSONObject file=new JSONObject(text);
        assert file.getInt("version")==3;
        JSONObject data=file.getJSONObject("data");
        assert data.remove("hints")!=null;
        return BackupChecks.envelope(data,version);
    }

    private static void loops() {
        assert Bookmarks.loopError(true,3123,8000,-1,-1)==null;
        assert Bookmarks.loopError(false,3623,8000,3123,-1)==null;
        assert Bookmarks.loopError(false,3622,8000,3123,-1).contains("0.5초");
        assert Bookmarks.loopError(false,3122,8000,3123,5000).contains("앞");
        assert Bookmarks.loopError(false,3123,8000,-1,-1).contains("먼저");
        assert Bookmarks.loopError(true,5001,8000,3123,5000).contains("앞");
        assert Bookmarks.loopError(true,4501,8000,3123,5000).contains("0.5초");
        assert Bookmarks.loopError(true,4500,8000,3123,5000)==null;
        assert Bookmarks.loopError(true,7501,8000,-1,-1)!=null;
        assert Bookmarks.loopError(true,7500,8000,-1,-1)==null;
    }

    public static void main(String[] args) throws Exception {
        loops();
        assert !Bookmarks.valid("a\nb","");
        assert !Bookmarks.valid("a".repeat(81),"");
        assert !Bookmarks.valid("","a".repeat(2001));
        assert Bookmarks.valid(TITLE,NOTE);
        HistoryChecks disk=new HistoryChecks();
        SharedPreferences prefs=disk.preferences();
        Set<String> original=Set.of("3123","5000");
        prefs.edit().putStringSet("bookmarks:A",original).apply();
        Bookmarks marks=Bookmarks.read(prefs,"A");
        assert marks.times().equals(original);
        assert marks.sameSecond(2999)==null && marks.sameSecond(4000)==null;
        assert marks.sameSecond(3000).ms==3123 && marks.sameSecond(3999).ms==3123;
        if(args.length==0 || !args[0].equals("--json")) {
            System.out.println("G4 time and A–B checks passed. Use --json for persistence and backup.");
            return;
        }
        JSONArray library=new JSONArray().put(new JSONObject().put("id","A")
                .put("name","영상.mp4").put("path","Movies/").put("size",500).put("duration",8));
        JSONObject web=new JSONObject();
        String v1=legacy(Backup.export(prefs,library,web,Backup.BOOKMARKS),1);
        assert new JSONObject(v1).getInt("version")==1;
        int ms=marks.sameSecond(3999).ms;
        marks.entries.put(ms,new Mark(ms,TITLE,NOTE,TOKEN));
        save(marks,prefs,"A");
        prefs=disk.preferences();
        assert prefs.getStringSet("bookmarks:A",Set.of()).equals(original);
        assert Bookmarks.previews(prefs).equals(Set.of(TOKEN));
        assert Bookmarks.read(prefs,"A").sameSecond(3100).name.equals(TITLE);

        Path dir=Files.createTempDirectory("bookmark-test-");
        ThumbnailCache cache=new ThumbnailCache(dir.toFile());
        cache.retain(Bookmarks.previews(prefs));
        byte[] data={1,2,3,4};
        cache.get(TOKEN,false,()->data);
        assert cache.bytes()==data.length;
        cache.trimMemory();
        assert Arrays.equals(data,cache.get(TOKEN,false,()->null));
        cache.clear();
        assert cache.get(TOKEN,false,()->null)==null && cache.bytes()==0;
        assert Bookmarks.read(disk.preferences(),"A").entries.get(ms).memo.equals(NOTE);

        String v2=legacy(Backup.export(prefs,library,web,Backup.BOOKMARKS),2);
        assert new JSONObject(v2).getInt("version")==2 && !v2.contains(TOKEN);
        SharedPreferences restored=new HistoryChecks().preferences();
        apply(Backup.preview(restored,library,web,v1),restored);
        assert Bookmarks.read(restored,"A").times().equals(original);
        Map<String,?> before=restored.getAll();
        Backup.Plan upgrade=Backup.preview(restored,library,web,v2);
        assert upgrade.added==1 && upgrade.duplicates==1;
        apply(upgrade,restored);
        Mark imported=Bookmarks.read(restored,"A").entries.get(ms);
        assert imported.name.equals(TITLE) && imported.memo.equals(NOTE) && imported.preview.isEmpty();
        assert Backup.preview(restored,library,web,v2).added==0;
        assert Backup.preview(restored,library,web,v1).added==0;
        SharedPreferences.Editor rollback=restored.edit();
        upgrade.rollback(rollback,before);
        rollback.apply();
        assert before.equals(restored.getAll());
        try {
            Backup.preview(restored,library,web,v2.replace(TITLE,"편집"));
            throw new AssertionError("Modified note accepted without a matching checksum.");
        } catch(IllegalArgumentException expected) {assert before.equals(restored.getAll());}

        Set<String> memory=new HashSet<>();
        Bookmarks temp=Bookmarks.temporary(memory);
        temp.entries.put(456,new Mark(456,"임시","비공개",""));
        temp.saveTemporary(memory);
        assert Bookmarks.temporary(memory).entries.get(456).memo.equals("비공개");
        memory.clear();
        assert Bookmarks.temporary(memory).entries.isEmpty();
        assert !prefs.getAll().toString().contains("비공개");

        cache.get(TOKEN,false,()->data);
        Bookmarks target=new Bookmarks();
        target.entries.put(ms,new Mark(ms,"대상","",""));
        target.entries.put(3890,new Mark(3890,"다른 메모","",""));
        save(target,prefs,"B");
        VideoState.move(prefs,"A","B");
        assert !prefs.contains("bookmarks:A") && !prefs.contains("bookmarkInfo:A");
        Bookmarks moved=Bookmarks.read(prefs,"B");
        assert moved.times().equals(Set.of("3123","3890","5000"));
        Mark combined=moved.entries.get(ms);
        assert combined.name.equals("대상") && combined.memo.equals(NOTE) && combined.preview.equals(TOKEN);
        assert Bookmarks.previews(prefs).equals(Set.of(TOKEN));
        VideoState.move(prefs,"B","");
        assert !prefs.contains("bookmarks:B") && !prefs.contains("bookmarkInfo:B");
        cache.retain(Bookmarks.previews(prefs));
        assert cache.bytes()==0;
        Files.delete(dir);
        System.out.println("G4 bookmark edits, loops, cache, moves and v1/v2 backups passed.");
    }
}
