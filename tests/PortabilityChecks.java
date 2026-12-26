package kr.lumi.player;

import android.content.SharedPreferences;
import kr.lumi.player.Bookmarks.Mark;
import kr.lumi.player.SavedPlaylists.Playlist;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Existing labels and timestamps must survive even when restoring into the same library. */
final class PortabilityChecks {
    private static final String TOKEN="32f2002b-4a4b-44cf-9c12-3ac7f4b63a26";
    private static final String URI="content://provider/private-label/secret";

    private static void sameSecond() {
        Bookmarks marks=new Bookmarks();
        marks.entries.put(1500,new Mark(1500,"내 이름","",TOKEN));
        assert marks.merge(new Mark(1000,"다른 이름","메모",""));
        assert !marks.merge(new Mark(1999,"다른 이름","다른 메모",""));
        assert marks.times().equals(Set.of("1500"));
        Mark original=marks.sameSecond(1900);
        assert original.ms==1500 && original.name.equals("내 이름")
                && original.memo.equals("메모") && original.preview.equals(TOKEN);
        assert marks.merge(new Mark(2000,"새 초","",TOKEN));
        assert marks.entries.get(2000).preview.isEmpty();
        // Do not delete a second pre-existing legacy offset or annotate its neighbor.
        marks.entries.put(1912,new Mark(1912,"","",""));
        assert marks.merge(new Mark(1912,"정확한 위치","",""));
        assert marks.sameSecond(1912).name.equals("정확한 위치") && marks.times().size()==3;
        assert marks.merge(new Mark(Integer.MAX_VALUE,"","",""));
        assert !marks.merge(new Mark(Integer.MAX_VALUE-1,"","",""));
    }

    private static JSONObject video(String id) throws Exception {
        return new JSONObject().put("id",id).put("path","Movies/").put("name",id+".mp4")
                .put("duration",80).put("size",1000).put("modified",100);
    }

    private static void apply(SharedPreferences target,Backup.Plan plan) {
        SharedPreferences.Editor editor=target.edit();
        plan.apply(editor);
        editor.apply();
    }

    private static List<String> labels(String text) throws Exception {
        JSONArray rows=new JSONObject(text).getJSONObject("data").getJSONArray("playlists");
        List<String> names=new ArrayList<>();
        for(int i=0;i<rows.length();i++)names.add(rows.getJSONArray(i).getString(0));
        return names;
    }

    private static String legacyBackup(String name,int version) throws Exception {
        JSONArray lists=new JSONArray().put(new JSONArray().put(name).put(new JSONArray()));
        JSONObject data=new JSONObject().put("playlists",lists);
        return BackupChecks.envelope(data,version);
    }

    private static void legacyLabels() throws Exception {
        JSONArray rows=new JSONArray();
        for(String name:List.of("\u00a0여행","명상\u2028요가")) {
            String alias=SavedPlaylists.portableNames(List.of(new Playlist(name))).keySet().iterator().next();
            for(int version:List.of(1,2)) {
                SharedPreferences target=new HistoryChecks().preferences();
                String text=legacyBackup(name,version);
                apply(target,Backup.preview(target,rows,new JSONObject(),text));
                assert SavedPlaylists.read(target).get(0).name.equals(alias);
                assert Backup.preview(target,rows,new JSONObject(),text).added==0;
            }
        }
        for(String invalid:List.of(URI,"\t","a\rb","x".repeat(81))) {
            try {
                Backup.preview(new HistoryChecks().preferences(),rows,new JSONObject(),legacyBackup(invalid,1));
                throw new AssertionError("Forbidden legacy name accepted.");
            } catch(IllegalArgumentException expected) { /* The old validator also rejected these. */ }
        }
    }

    private static void playlists(JSONArray all,JSONObject web) throws Exception {
        SharedPreferences source=new HistoryChecks().preferences();
        for(String invalid:List.of(URI,"\u00a0","a\rb","x".repeat(81),"시험\u2028영상"))
            assert SavedPlaylists.add(source,invalid,true,Map.of("a","A"))==-1;
        assert !source.contains(SavedPlaylists.KEY);
        assert SavedPlaylists.add(source,"  My 영상  ",true,Map.of("a","A"))==0;
        assert SavedPlaylists.add(source,"MY 영상",true,Map.of("a","A"))==-1;
        assert SavedPlaylists.read(source).get(0).name.equals("My 영상");

        // Reserve a valid label matching the generated one, even if that list
        // disappears from the export because its only video is inaccessible.
        Playlist old=new Playlist(URI);
        old.titles.put("a","A");
        String generated=SavedPlaylists.portableNames(List.of(old)).keySet().iterator().next();
        Playlist reserved=new Playlist(generated);
        reserved.titles.put("b","B");
        Playlist other=new Playlist("이름\t제어");
        other.titles.put("a","A");
        Playlist mixed=new Playlist("연습");
        mixed.titles.put("b","B");
        mixed.titles.put("a","A");
        List<Playlist> local=List.of(old,reserved,other,mixed);
        String original=SavedPlaylists.encode(local);
        source.edit().putString(SavedPlaylists.KEY,original).apply();
        JSONArray filtered=new JSONArray().put(all.get(0));
        String full=Backup.export(source,all,web,Backup.PLAYLISTS);
        String limited=Backup.export(source,filtered,web,Backup.PLAYLISTS);
        assert original.equals(source.getString(SavedPlaylists.KEY,""));
        assert !full.contains("private-label") && !full.contains("secret");
        List<String> names=labels(full);
        assert names.size()==4 && names.stream().allMatch(SavedPlaylists::validName);
        assert names.get(1).equals(generated) && !names.get(0).equals(generated);
        assert labels(limited).equals(List.of(names.get(0),names.get(2),"연습"));
        assert Backup.preview(source,all,web,full).added==0;
        assert Backup.preview(source,filtered,web,limited).added==0;
        SharedPreferences target=new HistoryChecks().preferences();
        apply(target,Backup.preview(target,all,web,full));
        assert labels(Backup.export(target,all,web,Backup.PLAYLISTS)).equals(names);
        assert SavedPlaylists.read(target).get(3).playable(id->true).equals(List.of("b","a"));
        assert Backup.preview(target,all,web,full).added==0;
    }

    private static void bookmarks(JSONArray all,JSONObject web) throws Exception {
        SharedPreferences source=new HistoryChecks().preferences(),target=new HistoryChecks().preferences();
        Bookmarks old=new Bookmarks();
        old.entries.put(1000,new Mark(1000,"백업","",""));
        old.entries.put(1999,new Mark(1999,"","설명",""));
        old.entries.put(2000,new Mark(2000,"끝","",""));
        SharedPreferences.Editor edit=source.edit();
        old.stage(edit,"a");
        edit.apply();
        String text=Backup.export(source,all,web,Backup.BOOKMARKS);
        Backup.Plan fresh=Backup.preview(target,all,web,text);
        assert fresh.added==2 && fresh.duplicates==1;
        apply(target,fresh);
        Bookmarks result=Bookmarks.read(target,"a");
        assert result.times().equals(Set.of("1000","2000"));
        assert result.entries.get(1000).name.equals("백업") && result.entries.get(1000).memo.equals("설명");
        assert Backup.preview(target,all,web,text).added==0;
        Bookmarks local=new Bookmarks();
        local.entries.put(1456,new Mark(1456,"로컬","",TOKEN));
        edit=target.edit();
        local.stage(edit,"a");
        edit.apply();
        apply(target,Backup.preview(target,all,web,text));
        result=Bookmarks.read(target,"a");
        assert result.times().equals(Set.of("1456","2000"));
        Mark mark=result.entries.get(1456);
        assert mark.name.equals("로컬") && mark.memo.equals("설명") && mark.preview.equals(TOKEN);
        assert Backup.preview(target,all,web,text).added==0;
    }

    public static void main(String[] args) throws Exception {
        assert SavedPlaylists.validName("x".repeat(80));
        assert !SavedPlaylists.validName(URI) && !SavedPlaylists.validName("a\tb");
        assert SavedPlaylists.trimName("\u00a0 영화  ").equals("영화");
        sameSecond();
        if(args.length==0 || !"--json".equals(args[0])) {
            System.out.println("Playlist names and same-second merging passed; use --json for backup round trips.");
            return;
        }
        JSONArray all=new JSONArray().put(video("a")).put(video("b"));
        legacyLabels();
        playlists(all,new JSONObject());
        bookmarks(all,new JSONObject());
        System.out.println("Legacy labels, filtered aliases, playlist and bookmark round trips passed.");
    }
}
