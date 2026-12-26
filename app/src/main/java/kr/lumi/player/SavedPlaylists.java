package kr.lumi.player;

import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONException;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/** Saved lists contain opaque library IDs and a label for when a file is unavailable.
 * Each read returns an independent snapshot, never the mutable playback queue. */
final class SavedPlaylists {
    static final String KEY="savedPlaylists";
    static final int NAME_LIMIT=80;
    static final class Playlist {
        final String name;
        final LinkedHashMap<String,String> titles=new LinkedHashMap<>();
        Playlist(String name) {this.name=name;}

        List<String> playable(Predicate<String> available) {
            List<String> ids=new ArrayList<>();
            for(String id:titles.keySet())if(available.test(id))ids.add(id);
            return ids;
        }
    }

    private SavedPlaylists() {}

    private static boolean padding(char value) {
        return Character.getType(value)==Character.SPACE_SEPARATOR || value=='\ufeff';
    }

    static String trimName(String value) {
        int start=0,end=value.length();
        while(start<end && padding(value.charAt(start)))start++;
        while(end>start && padding(value.charAt(end-1)))end--;
        return value.substring(start,end);
    }

    static boolean validName(String name) {
        return name!=null && !name.isEmpty() && name.length()<=NAME_LIMIT && name.equals(trimName(name))
                && !name.contains("://") && name.chars().noneMatch(c->
                Character.isISOControl(c) || c==0x2028 || c==0x2029);
    }

    /**
     * Older versions accepted labels that cannot be exported safely. Give only
     * those lists an opaque, stable backup label. Never modify the original.
     * Reserve normal labels before assigning aliases and before filtering videos,
     * so changing media permissions cannot rename another list in the backup.
     */
    static Map<String,Playlist> portableNames(List<Playlist> lists) {
        Set<String> taken=new HashSet<>();
        Map<Playlist,String> original=new LinkedHashMap<>();
        for(Playlist list:lists)if(validName(list.name) && taken.add(LibrarySelection.normalized(list.name)))
            original.put(list,list.name);
        Map<String,Playlist> result=new LinkedHashMap<>();
        for(Playlist list:lists) {
            String name=original.get(list);
            if(name==null) {
                UUID token=UUID.nameUUIDFromBytes(("LumiPlayer:playlist:"+list.name).getBytes(StandardCharsets.UTF_8));
                String base="이전 재생목록 "+token.toString().replace("-","").substring(0,12);
                name=base;
                int suffix=2;
                while(!taken.add(LibrarySelection.normalized(name)))name=base+" ("+(suffix++)+")";
            }
            result.put(name,list);
        }
        return result;
    }

    // Versions 1 and 2 checked String.trim() for blanks. A nonbreaking space
    // or Unicode line separator was accepted there, so carry such labels over
    // using the same aliases as on-device upgrades. Do not relax URI checks.
    static List<String> legacyNames(JSONArray rows) throws JSONException {
        Set<String> seen=new HashSet<>();
        List<Playlist> legacy=new ArrayList<>();
        for(int i=0;i<rows.length();i++) {
            Object value=rows.getJSONArray(i).get(0);
            if(!(value instanceof String name) || name.length()>NAME_LIMIT || name.trim().isEmpty()
                    || name.contains("://") || name.chars().anyMatch(Character::isISOControl)
                    || !seen.add(LibrarySelection.normalized(name)))
                throw new IllegalArgumentException("재생목록 이름이 올바르지 않습니다.");
            legacy.add(new Playlist(name));
        }
        return new ArrayList<>(portableNames(legacy).keySet());
    }

    static List<Playlist> read(SharedPreferences prefs) {
        List<Playlist> lists=new ArrayList<>();
        try {
            JSONArray data=new JSONArray(prefs.getString(KEY,"[]"));
            for(int i=0;i<data.length();i++) {
                JSONArray row=data.getJSONArray(i);
                Playlist list=new Playlist(row.getString(0));
                for(int j=1;j+1<row.length();j+=2)list.titles.put(row.getString(j),row.getString(j+1));
                lists.add(list);
            }
        } catch(JSONException corrupt) {
            // Do not replace an unreadable collection with a partial one.
            throw new IllegalStateException("재생목록을 불러올 수 없습니다.",corrupt);
        }
        return lists;
    }

    static String encode(List<Playlist> lists) {
        JSONArray data=new JSONArray();
        for(Playlist list:lists) {
            JSONArray row=new JSONArray().put(list.name);
            list.titles.forEach((key,value)->row.put(key).put(value));
            data.put(row);
        }
        return data.toString();
    }

    private static void write(SharedPreferences.Editor editor,List<Playlist> lists) {
        editor.putString(KEY,encode(lists));
    }

    /** Number of duplicates skipped, or -1 if a new name collides or an old list disappeared. */
    static int add(SharedPreferences prefs,String name,boolean create,Map<String,String> items) {
        if(name==null)return -1;
        if(create) {
            name=trimName(name);
            if(!validName(name))return -1;
        }
        synchronized(VideoState.class) {
            List<Playlist> lists=read(prefs);
            Playlist destination=null;
            String key=LibrarySelection.normalized(name);
            for(Playlist list:lists) {
                if(LibrarySelection.normalized(list.name).equals(key))destination=list;
            }
            if(create==(destination!=null))return -1;
            if(create) {
                destination=new Playlist(name);
                lists.add(destination);
            }
            int duplicates=0,added=0;
            for(Map.Entry<String,String> item:items.entrySet()) {
                String id=item.getKey();
                if(id.startsWith("once_") || id.isEmpty() || id.endsWith("/"))continue;
                if(destination.titles.putIfAbsent(id,item.getValue())!=null)duplicates++;
                else added++;
            }
            if(added>0) {
                SharedPreferences.Editor editor=prefs.edit();
                write(editor,lists);
                editor.apply();
            }
            return duplicates;
        }
    }

    /** Remove only a saved list or one of its entries. Never touch a media URI. */
    static void remove(SharedPreferences prefs,String name,String id) {
        synchronized(VideoState.class) {
            List<Playlist> lists=read(prefs);
            if(id==null)lists.removeIf(list->list.name.equals(name));
            else for(Playlist list:lists)if(list.name.equals(name))list.titles.remove(id);
            SharedPreferences.Editor editor=prefs.edit();
            write(editor,lists);
            editor.apply();
        }
    }

    // VideoState owns the lock and the editor. Confirmed permanent deletes leave
    // a placeholder so another document at the old path cannot inherit a slot.
    static void rekey(SharedPreferences prefs,SharedPreferences.Editor editor,String from,String to) {
        if(!prefs.contains(KEY))return;
        List<Playlist> lists;
        try {lists=read(prefs);}
        catch(IllegalStateException corrupt) {return;}
        boolean changed=false;
        for(Playlist list:lists) {
            if(!list.titles.containsKey(from))continue;
            String replacement=to.isEmpty()?"missing_"+UUID.randomUUID():to;
            LinkedHashMap<String,String> updated=new LinkedHashMap<>();
            list.titles.forEach((id,title)->updated.putIfAbsent(id.equals(from)?replacement:id,title));
            list.titles.clear();
            list.titles.putAll(updated);
            changed=true;
        }
        if(changed)write(editor,lists);
    }
}
