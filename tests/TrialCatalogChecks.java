package kr.lumi.player;

import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.List;

/** Compose uses the current accessible publication and the same favorite and history keys. */
final class TrialCatalogChecks {
    private static JSONObject row(String id,String name,String path,int modified) throws Exception {
        return new JSONObject().put("id",id).put("name",name)
                .put("path",path).put("duration",90).put("modified",modified);
    }
    private static List<String> ids(TrialCatalog catalog,String text,boolean favorites) {
        return catalog.search(text,favorites).stream().map(entry->entry.id).toList();
    }

    public static void main(String[] args) throws Exception {
        if(args.length==0 || !args[0].equals("--json")) {
            System.out.println("Use --json to test the Compose catalog projection.");
            return;
        }
        SharedPreferences prefs=new HistoryChecks().preferences();
        prefs.edit().putBoolean("favorite:b",true).putBoolean("favorite:missing",true)
                .putInt("position:b",12345).putString("folderOptions","{}").apply();
        var before=prefs.getAll();
        JSONArray rows=new JSONArray()
                .put(row("a","Lecture.mp4","Movies/강의/",1))
                .put(row("b","강의 02.mp4","DCIM/",3))
                .put(row("c","운동.mp4","DCIM/",2))
                .put(row("b","중복.mp4","DCIM/",0))
                .put(row("once_123","한 번 열기.mp4","DCIM/",4));
        TrialCatalog catalog=new TrialCatalog(rows,prefs);
        assert ids(catalog,"",false).equals(List.of("b","c","a"));
        assert ids(catalog,"",true).equals(List.of("b"));
        assert ids(catalog,"  leCTurE  ",false).equals(List.of("a"));
        assert ids(catalog,"dcim",true).equals(List.of("b"));
        assert ids(catalog,"강의",false).equals(List.of("b","a"));
        assert ids(catalog,"\u1100\u1161\u11bc\u110b\u1174",true).equals(List.of("b"));
        assert ids(catalog,"강의",true).equals(List.of("b"));
        // Access removed. No stale favorite may reintroduce the previously visible item.
        catalog=new TrialCatalog(new JSONArray().put(rows.get(0)),prefs);
        assert ids(catalog,"dcim",false).isEmpty() && ids(catalog,"",true).isEmpty();
        assert before.equals(prefs.getAll());
        rows=new JSONArray();
        for(int i=0;i<20000;i++)rows.put(row("m"+i,"Lesson "+i+".mp4","DCIM/",i));
        catalog=new TrialCatalog(rows,prefs);
        assert ids(catalog,"lesson 19999",false).equals(List.of("m19999"));
        assert catalog.search("lesson",false).size()==20000;
        System.out.println("Compose catalog filtering, access reduction, favorites and 20k search passed.");
    }
}
