package kr.lumi.player;

import android.content.SharedPreferences;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;

/** PlaybackService owns these keys. The WebView uses seconds, the player uses milliseconds. */
final class PlaybackHistory {
    static final int UNPLAYED=1, IN_PROGRESS=2, COMPLETE=3;
    private PlaybackHistory() {}

    /** A temporary session never gets a storage key, even for an existing library item. */
    static String recordId(String id,boolean privatePlayback) {
        if(privatePlayback || id==null || id.isEmpty() || id.startsWith("once_") || id.indexOf(':')>=0)
            return null;
        return id;
    }

    static int position(SharedPreferences prefs,String id) {
        return Math.max(0,prefs.getInt("position:"+id,0));
    }

    static int resumePoint(int milliseconds,double lengthSeconds) {
        if(milliseconds<0 || (lengthSeconds>0 && milliseconds>=Math.round(lengthSeconds*1000)))return 0;
        return milliseconds;
    }

    /** Choosing a queue entry and choosing its initial playhead are independent. */
    enum Start {
        DEFAULT, RESUME, RESTART, RETRY;

        int offset(SharedPreferences prefs,String id,int offeredMs,double lengthSeconds) {
            // Explicit starts do not modify history. Only actual playback writes a checkpoint.
            if(this==RESTART)return 0;
            // A retry must preserve the failed attempt's position, including zero.
            if(this!=RETRY && (prefs.getBoolean("webHistoryImported",false) || prefs.contains("position:"+id)))
                offeredMs=position(prefs,id);
            return resumePoint(offeredMs,lengthSeconds);
        }

        boolean ask(SharedPreferences prefs,int startMs) {
            return this==DEFAULT && startMs>=1000 && !prefs.getBoolean("autoResume",false);
        }
    }

    static int status(SharedPreferences prefs,String id) {
        int value=prefs.getInt("status:"+id,UNPLAYED);
        if(position(prefs,id)>0)return IN_PROGRESS;
        return value==COMPLETE || value==IN_PROGRESS?value:UNPLAYED;
    }

    // 1.0.1's fallback UI wrote "in progress" on open, before any frames played.
    // Only the fallback had explicit completion records; a zero offset alone proves nothing.
    static void upgrade(SharedPreferences prefs) {
        if(prefs.getBoolean("historyV2",false))return;
        SharedPreferences.Editor edit=prefs.edit();
        for(String key:prefs.getAll().keySet()) {
            if(!key.startsWith("status:"))continue;
            String id=key.substring("status:".length());
            if(position(prefs,id)>0)edit.putInt(key,IN_PROGRESS);
            else if(prefs.getInt(key,UNPLAYED)!=COMPLETE)edit.remove(key);
        }
        edit.putBoolean("historyV2",true).apply();
    }

    static boolean save(SharedPreferences prefs,String id,int positionMs,boolean completed) {
        return save(prefs,id,positionMs,completed,false);
    }

    static boolean save(SharedPreferences prefs,String id,int positionMs,boolean completed,boolean firstOutput) {
        if(id==null || id.isEmpty())return false;
        int offset=completed?0:Math.max(0,positionMs);
        int state=completed?COMPLETE:IN_PROGRESS;
        if(!firstOutput && prefs.getInt("status:"+id,0)==state && position(prefs,id)==offset)return false;
        // A new viewing can start exactly at the previous checkpoint. Its new watch
        // date retires a dismissal of the previous viewing from the resume banner.
        long seen=System.currentTimeMillis();
        if(seen==prefs.getLong("seen:"+id,0))seen++;
        synchronized(VideoState.class) {
            prefs.edit().putInt("position:"+id,offset).putInt("status:"+id,state)
                    .putLong("seen:"+id,seen).apply();
        }
        return true;
    }

    static boolean clear(SharedPreferences prefs,String id) {
        if(recordId(id,false)==null)return false;
        synchronized(VideoState.class) {
            remove(prefs.edit(),id).apply();
        }
        return true;
    }

    private static SharedPreferences.Editor remove(SharedPreferences.Editor edit,String id) {
        return edit.remove("position:"+id).remove("status:"+id).remove("seen:"+id);
    }

    /** Keep undated legacy entries. Only a known last-played timestamp can expire. */
    static int prune(SharedPreferences prefs,int days,long now) {
        if((days!=7 && days!=30 && days!=90) || now<=0)return 0;
        long cutoff=now-days*86_400_000L;
        synchronized(VideoState.class) {
            SharedPreferences.Editor edit=prefs.edit();
            int count=0;
            for(var entry:prefs.getAll().entrySet()) {
                String key=entry.getKey();
                if(!key.startsWith("seen:") || !(entry.getValue() instanceof Long seen)
                        || seen<=0 || seen>cutoff)continue;
                String id=recordId(key.substring(5),false);
                if(id==null)continue;
                remove(edit,id);
                count++;
            }
            if(count>0)edit.apply();
            return count;
        }
    }

    static void merge(SharedPreferences prefs,SharedPreferences.Editor edit,String id,
                      double seconds,long seen) {
        // A native state was written by a newer playback session or by a confirmed end.
        if(id.isEmpty() || id.indexOf(':')>=0 || prefs.contains("status:"+id))return;
        int legacy=Double.isFinite(seconds) && seconds>0 && seconds<=Integer.MAX_VALUE/1000d
                ?(int)Math.round(seconds*1000):0;
        int saved=position(prefs,id);
        int offset=saved>0?saved:legacy;
        if(offset>0)edit.putInt("position:"+id,offset).putInt("status:"+id,IN_PROGRESS);
        if(seen>0 && !prefs.contains("seen:"+id))edit.putLong("seen:"+id,seen);
    }

    // Called once on the WebView bridge thread, before the library is requested.
    // Confirm the disk write before allowing the UI to retire its old copy.
    static boolean importWeb(SharedPreferences prefs,String data) {
        if(prefs.getBoolean("webHistoryImported",false))return true;
        if(data==null)return false;
        try {
            JSONObject records=new JSONObject(data);
            SharedPreferences.Editor edit=prefs.edit();
            for(Iterator<String> keys=records.keys();keys.hasNext();) {
                String id=keys.next();
                JSONObject row=records.optJSONObject(id);
                if(row!=null)merge(prefs,edit,id,row.optDouble("position",0),row.optLong("seen",0));
            }
            boolean saved=edit.putBoolean("webHistoryImported",true).commit();
            if(!saved)prefs.edit().remove("webHistoryImported").apply();
            return saved;
        } catch(JSONException invalid) {
            return false;
        }
    }

    static String snapshot(SharedPreferences prefs) {
        Set<String> ids=new HashSet<>();
        for(String key:prefs.getAll().keySet()) {
            if(key.startsWith("position:") || key.startsWith("status:") || key.startsWith("seen:"))
                ids.add(key.substring(key.indexOf(':')+1));
        }
        JSONObject result=new JSONObject();
        try {
            for(String id:ids) {
                result.put(id,new JSONObject().put("position",position(prefs,id)/1000d)
                        .put("status",status(prefs,id)).put("seen",prefs.getLong("seen:"+id,0)));
            }
        } catch(JSONException e) {throw new IllegalStateException(e);}
        return result.toString();
    }
}
