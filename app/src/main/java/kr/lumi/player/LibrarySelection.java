package kr.lumi.player;

import org.json.JSONObject;

import java.text.Normalizer;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Expand only the rows in the current filtered view. A folder's preview ID is not its key. */
final class LibrarySelection {
    final Set<String> keys=new LinkedHashSet<>();
    final Set<String> folders=new LinkedHashSet<>();
    final Set<String> ids=new LinkedHashSet<>();
    long bytes;
    boolean unknownSize;
    private boolean directOnly=true;

    static String key(JSONObject row) {return row.optString("group",row.optString("id"));}

    static String normalized(String value) {
        return Normalizer.normalize(value,Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
    }

    static boolean matches(String name,String path,String query,Map<String,String> cache) {
        return query.isEmpty() || cache.computeIfAbsent(name,LibrarySelection::normalized).contains(query)
                || cache.computeIfAbsent(path,LibrarySelection::normalized).contains(query);
    }

    static boolean inScope(String path,String directory,Set<String> excluded) {
        if(!path.startsWith(directory))return false;
        if(excluded.isEmpty())return true;
        for(int i=path.lastIndexOf('/');i>=0;i=path.lastIndexOf('/',i-1))
            if(excluded.contains(path.substring(0,i+1)))return false;
        return true;
    }

    LibrarySelection(List<JSONObject> rows,Set<String> selected,Map<String,List<JSONObject>> members) {
        for(JSONObject row:rows) {
            String key=key(row);
            if(!selected.contains(key))continue;
            keys.add(key);
            if(row.has("group")) {
                folders.add(key);
                for(JSONObject video:members.get(key))include(video);
            } else include(row);
        }
    }

    private void include(JSONObject video) {
        if(!ids.add(video.optString("id")))return;
        long size=video.optLong("size",-1);
        if(size<0)unknownSize=true;
        else bytes+=size;
        directOnly&=video.optBoolean("direct");
    }

    boolean foldersOnly() {return !folders.isEmpty() && folders.size()==keys.size();}
    boolean removable() {return !ids.isEmpty() && folders.isEmpty() && directOnly;}
}
