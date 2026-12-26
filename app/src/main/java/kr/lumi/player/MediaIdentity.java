package kr.lumi.player;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Keep the original public key while an authorized MediaStore row is edited.
 * Never look up a video by title, size alone or a URI that the scan did not return.
 * Only videos with user data need a persistent, opaque creation token.
 */
final class MediaIdentity {
    static final String PREFIX="mediaIdentity:";
    private final Map<String,String> byToken=new HashMap<>();
    private final Map<String,String> bound=new HashMap<>();
    private final Set<String> recorded=new HashSet<>();
    private final Set<String> conflicts=new HashSet<>();
    final Set<String> legacy=new HashSet<>();

    MediaIdentity(SharedPreferences prefs) {
        for(Map.Entry<String,?> entry:prefs.getAll().entrySet()) {
            String key=entry.getKey();
            if(key.startsWith(PREFIX)) {
                if(entry.getValue() instanceof String token)bound.put(key.substring(PREFIX.length()),token);
            } else if(key.equals(SavedPlaylists.KEY) && entry.getValue() instanceof String list) {
                playlist(list,recorded::add);
            } else if(key.startsWith("resolved:") && entry.getValue() instanceof String id) {
                if(media(id))recorded.add(id);
            } else {
                String id=source(key);
                if(id!=null)recorded.add(id);
            }
        }
        legacy.addAll(recorded);
        legacy.removeAll(bound.keySet());
        bound.forEach((id,token)->byToken.merge(token,id,(one,two)->""));
    }

    static void playlist(String data,Consumer<String> accept) {
        if(data==null)return;
        try {
            JSONArray lists=new JSONArray(data);
            for(int i=0;i<lists.length();i++) {
                JSONArray row=lists.getJSONArray(i);
                for(int j=1;j+1<row.length();j+=2) {
                    String id=row.optString(j);
                    if(media(id))accept.accept(id);
                }
            }
        } catch(JSONException invalid) { /* Never rewrite a damaged playlist during a scan. */ }
    }

    private static boolean media(String id) {
        return id.length()>3 && id.charAt(0)=='m' && Character.isDigit(id.charAt(1)) && id.indexOf('_')>1;
    }

    static String source(String key) {
        int split=key.lastIndexOf(':');
        if(split<0 || !key.startsWith("m",split+1) || key.startsWith(RecordImage.ID) || key.startsWith(PREFIX))return null;
        String id=key.substring(split+1);
        return media(id)?id:null;
    }

    static String token(String volume,long row,String birth) {
        if(volume==null || birth==null)return null;
        String value=volume+"|"+row+"|"+birth;
        return UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8)).toString();
    }

    String resolve(long row,long bytes,String token,String previous,Set<String> occupied) {
        String prefix="m"+row+"_";
        String id=prefix+bytes;
        if("".equals(previous) && legacy.contains(id))conflicts.add(id);
        if(token!=null) {
            String saved=byToken.get(token);
            if(saved!=null && saved.startsWith(prefix) && !occupied.contains(saved))return saved;
            if(previous!=null && previous.startsWith(prefix) && legacy.contains(previous)
                    && !recorded.contains(id))id=previous;
        }
        // An ID can recur on another volume or after deletion. Keep the original
        // state isolated, even for a replacement with exactly the same byte size.
        if(occupied.contains(id) || bound.containsKey(id) || conflicts.contains(id)) {
            String alternative=prefix+(token!=null?token:"unknown_"+bytes);
            if(occupied.contains(alternative))return prefix+UUID.randomUUID();
            return alternative;
        }
        return id;
    }

    void linked(String id) {
        if(media(id)) {
            recorded.add(id);
            if(!bound.containsKey(id))legacy.add(id);
        }
    }

    void finish(SharedPreferences prefs,Map<String,VideoLibrary.Target> sources) {
        SharedPreferences.Editor changes=null;
        for(String id:legacy) {
            VideoLibrary.Target row=sources.get(id);
            String token=row!=null?row.identity:conflicts.contains(id)?"":null;
            if(token==null)continue;
            if(changes==null)changes=prefs.edit();
            // Remember disproved legacy matches even after discarding the old
            // cache, otherwise the same replacement could inherit them on rescan.
            changes.putString(PREFIX+id,token);
        }
        for(String id:bound.keySet())if(!recorded.contains(id)) {
            if(changes==null)changes=prefs.edit();
            changes.remove(PREFIX+id);
        }
        if(changes!=null)changes.apply();
    }
}
