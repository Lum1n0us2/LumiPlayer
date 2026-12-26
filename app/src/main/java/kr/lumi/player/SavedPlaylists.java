package kr.lumi.player;

import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

/** Saved lists contain opaque library IDs and a label for when a file is unavailable.
 * Each read returns an independent snapshot, never the mutable playback queue. */
final class SavedPlaylists {
    static final String KEY="savedPlaylists";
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
        synchronized(VideoState.class) {
            List<Playlist> lists=read(prefs);
            Playlist destination=null;
            for(Playlist list:lists) {
                if(LibrarySelection.normalized(list.name).equals(LibrarySelection.normalized(name)))destination=list;
            }
            if(name.trim().isEmpty() || create==(destination!=null))return -1;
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
