package kr.lumi.player;

import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** A read-only projection of an already permission-filtered publication. No independent index on disk. */
final class TrialCatalog {
    static final class Entry {
        final String id,name,path;
        final int seconds;
        final boolean favorite;
        private final String normalizedName,normalizedPath;
        private final long modified;

        Entry(JSONObject row,SharedPreferences prefs,Map<String,String> paths) {
            id=row.optString("id");
            name=row.optString("name");
            path=row.optString("path",row.optString("folder"));
            seconds=row.optInt("duration");
            favorite=prefs.getBoolean("favorite:"+id,false);
            modified=row.optLong("modified");
            normalizedName=LibrarySelection.normalized(name);
            normalizedPath=paths.computeIfAbsent(path,LibrarySelection::normalized);
        }
    }

    private final List<Entry> rows;
    TrialCatalog(JSONArray publication,SharedPreferences prefs) {
        rows=new ArrayList<>(publication.length());
        Set<String> seen=new HashSet<>();
        Map<String,String> paths=new HashMap<>();
        for(int i=0;i<publication.length();i++) {
            JSONObject row=publication.optJSONObject(i);
            if(row==null)continue;
            String id=PlaybackHistory.recordId(row.optString("id"),false);
            if(id!=null && seen.add(id))rows.add(new Entry(row,prefs,paths));
        }
        rows.sort(Comparator.comparingLong((Entry row)->row.modified).reversed());
    }

    List<Entry> search(String input,boolean favorites) {
        String query=LibrarySelection.normalized(input.trim());
        if(query.isEmpty() && !favorites)return rows;
        List<Entry> selected=new ArrayList<>();
        for(Entry row:rows)if((!favorites || row.favorite)
                && (row.normalizedName.contains(query) || row.normalizedPath.contains(query)))selected.add(row);
        return selected;
    }
}
