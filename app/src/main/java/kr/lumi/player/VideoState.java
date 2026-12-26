package kr.lumi.player;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;

/** Change the identity only after a provider-confirmed rename or verified move.
 * The WebView can be absent for a whole session, so queue its changes on disk too. */
final class VideoState {
    private static final String CHANGES="fileChanges";
    private static final String[] KEYS={"seen:", "position:", "status:",
            "speed:", "aspect:", "caption:sync:", "audio:sync:", "audio:track:",
            "caption:choice:", "caption:uri:", "caption:name:"};

    private VideoState() {}

    static synchronized void move(SharedPreferences prefs,String from,String to) {
        if(from.equals(to))return;
        SharedPreferences.Editor edit=prefs.edit();
        RecordImage.move(prefs,edit,from,to);
        SavedPlaylists.rekey(prefs,edit,from,to);
        boolean previews=prefs.contains(Bookmarks.DETAILS+from);
        Bookmarks.move(prefs,edit,from,to);
        for(String prefix:KEYS) {
            String old=prefix+from, next=prefix+to;
            if(!prefs.contains(old))continue;
            edit.remove(old);
            if(to.isEmpty())continue;
            switch(prefix) {
                case "audio:track:", "caption:choice:", "caption:uri:", "caption:name:" ->
                        edit.putString(next,prefs.getString(old,""));
                case "seen:" -> edit.putLong(next,prefs.getLong(old,0));
                case "speed:" -> edit.putFloat(next,prefs.getFloat(old,1));
                default -> edit.putInt(next,prefs.getInt(old,0));
            }
        }
        JSONArray pending;
        try {pending=new JSONArray(prefs.getString(CHANGES,"[]"));}
        catch(JSONException invalid) {pending=new JSONArray();}
        pending.put(new JSONArray().put(from).put(to));
        edit.putString(CHANGES,pending.toString()).apply();
        if(previews)BookmarkCache.changed(prefs);
    }

    static synchronized String changes(SharedPreferences prefs) {
        return prefs.getString(CHANGES,"[]");
    }

    static synchronized void acknowledge(SharedPreferences prefs,String saved) {
        // If another operation has appended a change, replay the idempotent list.
        if(changes(prefs).equals(saved))prefs.edit().remove(CHANGES).apply();
    }
}
