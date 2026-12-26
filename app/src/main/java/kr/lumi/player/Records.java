package kr.lumi.player;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import androidx.room.Room;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Shared by the service, WebView bridge and both Android screens. The 1.x file
 * remains a write-ahead recovery copy. Only committed, read-back-verified Room
 * records can serve reads. Pending writes are immediately visible via 1.x.
 */
final class Records implements SharedPreferences {
    private static Records shared;
    private final SharedPreferences legacy;
    private final Supplier<LumiDatabase> factory;
    private final Executor io;
    private LumiDatabase db;
    private Map<String,Object> verified;
    private Function<String,String> locate;
    private volatile WeakReference<Map<String,VideoLibrary.Target>> media;
    private boolean scheduled,disabled,full=true;
    private final Set<String> pending=new HashSet<>();

    static synchronized SharedPreferences open(Context context) {
        if(shared==null) {
            Context app=context.getApplicationContext();
            shared=new Records(app.getSharedPreferences("basicLibrary",0),
                    ()->Room.databaseBuilder(app,LumiDatabase.class,"records.db").build(),
                    Executors.newSingleThreadExecutor());
        }
        return shared;
    }

    Records(SharedPreferences original,Supplier<LumiDatabase> factory,Executor io) {
        legacy=original;
        this.factory=factory;
        this.io=io;
        schedule();
    }

    // The provider remains authoritative. Retain no second 50k-item catalog.
    static void scanned(SharedPreferences prefs,Map<String,VideoLibrary.Target> sources) {
        if(!(prefs instanceof Records records))return;
        WeakReference<Map<String,VideoLibrary.Target>> index=new WeakReference<>(sources);
        records.media=index;
        records.catalog(key->{
            Map<String,VideoLibrary.Target> current=index.get();
            VideoLibrary.Target item=current==null?null:current.get(key);
            return item==null || item.uri==null?null:item.uri.toString();
        });
    }

    synchronized void catalog(Function<String,String> resolver) {
        locate=resolver;
        full=true;
        schedule();
    }

    // The bridge first provides the old WebView favorites after file moves and
    // restore recovery. Later calls provide individual changes, including false.
    static String favorites(SharedPreferences prefs,String data) {
        synchronized(VideoState.class) {
            try {
                JSONObject changes=new JSONObject(data);
                Editor edit=prefs.edit();
                boolean initial=changes.optBoolean("initial");
                JSONObject values=changes.getJSONObject("values");
                if(!initial || !prefs.getBoolean("favoritesImported",false)) {
                    Map<String,Boolean> previous=new HashMap<>();
                    for(java.util.Iterator<String> it=values.keys();it.hasNext();) {
                        String id=it.next();
                        if(PlaybackHistory.recordId(id,false)==null || id.contains("/") || id.startsWith("missing_"))continue;
                        String key="favorite:"+id;
                        previous.put(key,prefs.contains(key)?prefs.getBoolean(key,false):null);
                        if(Boolean.TRUE.equals(values.opt(id)))edit.putBoolean(key,true);
                        else if(!initial && Boolean.FALSE.equals(values.opt(id)))edit.remove(key);
                    }
                    if(initial)edit.putBoolean("favoritesImported",true);
                    if(!edit.commit()) {
                        // A failed SharedPreferences commit still mutates its memory image.
                        Editor undo=prefs.edit();
                        previous.forEach((key,value)->{
                            if(value==null)undo.remove(key);else undo.putBoolean(key,value);
                        });
                        if(initial)undo.remove("favoritesImported");
                        undo.apply();
                        return null;
                    }
                }
                if(!initial)return "[]";
                JSONArray ids=new JSONArray();
                for(Map.Entry<String,?> row:prefs.getAll().entrySet())
                    if(row.getKey().startsWith("favorite:") && Boolean.TRUE.equals(row.getValue()))
                        ids.put(row.getKey().substring("favorite:".length()));
                return ids.toString();
            } catch(JSONException | RuntimeException failure) {return null;}
        }
    }

    private synchronized void schedule() {
        if(!scheduled && !disabled) {
            scheduled=true;
            io.execute(this::drain);
        }
    }

    synchronized boolean usingRoom() {return !scheduled && !disabled && verified!=null;}

    private void drain() {
        try {
            if(db==null)db=factory.get();
            for(;;) {
                String single;
                Function<String,String> resolver;
                synchronized(this) {
                    single=!full && pending.size()==1?pending.iterator().next():null;
                    resolver=locate;
                    pending.clear();
                    full=false;
                }
                // Flush preceding apply() calls before publishing their database
                // projection. No UI thread waits for SQLite or this disk barrier.
                if(!legacy.edit().commit())throw new IllegalStateException("Cannot persist recovery copy");
                if(single==null || !checkpoint(single))reconcile(resolver);
                synchronized(this) {
                    if(pending.isEmpty() && !full) {
                        scheduled=false;
                        return;
                    }
                }
            }
        } catch(RuntimeException | LinkageError | OutOfMemoryError failure) {
            synchronized(this) {
                disabled=true;
                scheduled=false;
                verified=null;
                pending.clear();
            }
            // No content identifiers or file paths in production logs. Retry on next launch.
            Log.w("LumiRecords","Using recovery copy ("+failure.getClass().getSimpleName()+")");
            if(db!=null)try {db.close();}catch(RuntimeException ignored) {}
        }
    }

    // The common playback tick reads and writes one row regardless of library size.
    private boolean checkpoint(String source) {
        String offset="position:"+source,status="status:"+source,seen="seen:"+source;
        if(!legacy.contains(offset) || !legacy.contains(status) || !legacy.contains(seen))return false;
        int ms=legacy.getInt(offset,0),state=legacy.getInt(status,0);
        long date=legacy.getLong(seen,0);
        LumiDatabase.Library dao=db.library();
        LumiDatabase.Video result=db.runInTransaction(()->{
            if(dao.checkpoint(source,ms,state,date)!=1)return null;
            LumiDatabase.Video v=dao.bySource(source);
            if(v==null || !Objects.equals(v.position,ms) || !Objects.equals(v.status,state)
                    || !Objects.equals(v.seen,date))throw new IllegalStateException("Checkpoint mismatch");
            return v;
        });
        if(result==null)return false;
        synchronized(this) {
            verified.put(offset,result.position);
            verified.put(status,result.status);
            verified.put(seen,result.seen);
        }
        return true;
    }

    private void reconcile(Function<String,String> resolver) {
        Map<String,?> raw=legacy.getAll();
        RecordImage desired=RecordImage.from(raw,resolver==null?id->null:resolver);
        Map<String,Object> published=db.runInTransaction(()->{
            LumiDatabase.Library dao=db.library();
            RecordImage existing=RecordImage.read(dao);
            // Before the first authorized scan keep only exact prior matches.
            if(resolver==null)for(LumiDatabase.Video v:desired.videos.values()) {
                LumiDatabase.Video previous=existing.videos.get(v.source);
                if(previous!=null && v.id.equals(previous.id) && existing.uris.containsKey(v.id))
                    desired.uris.put(v.id,existing.uris.get(v.id));
            }
            if(!desired.uris.equals(existing.uris)) {
                existing.uris.clear();
                existing.uris.putAll(desired.uris);
                if(desired.matches(existing)) {
                    dao.clearLocations();
                    dao.insertLocations(desired.locations());
                } else desired.write(dao);
            } else if(!desired.matches(existing))desired.write(dao);
            else return existing.values();
            RecordImage actual=RecordImage.read(dao);
            if(!desired.matches(actual))throw new IllegalStateException("Migration verification failed");
            return actual.values();
        });
        if(!raw.containsKey(SavedPlaylists.KEY))published.remove(SavedPlaylists.KEY);
        synchronized(this) {verified=published;}
    }

    @Override public synchronized Map<String,?> getAll() {
        Map<String,Object> values=new HashMap<>(legacy.getAll());
        if(usingRoom())values.putAll(verified);
        return values;
    }

    private boolean inRoom(String key) {return usingRoom() && verified.containsKey(key);}
    @Override public synchronized boolean contains(String key) {return inRoom(key) || legacy.contains(key);}
    @Override public synchronized String getString(String k,String d) {
        return inRoom(k)?(String)verified.get(k):legacy.getString(k,d);
    }
    @SuppressWarnings("unchecked")
    @Override public synchronized Set<String> getStringSet(String k,Set<String> d) {
        return inRoom(k)?Collections.unmodifiableSet((Set<String>)verified.get(k)):legacy.getStringSet(k,d);
    }
    @Override public synchronized int getInt(String k,int d) {
        return inRoom(k)?(Integer)verified.get(k):legacy.getInt(k,d);
    }
    @Override public synchronized long getLong(String k,long d) {
        return inRoom(k)?(Long)verified.get(k):legacy.getLong(k,d);
    }
    @Override public synchronized boolean getBoolean(String k,boolean d) {
        return inRoom(k)?(Boolean)verified.get(k):legacy.getBoolean(k,d);
    }
    @Override public float getFloat(String k,float d) {return legacy.getFloat(k,d);}
    @Override public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) {
        legacy.registerOnSharedPreferenceChangeListener(l);
    }
    @Override public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) {
        legacy.unregisterOnSharedPreferenceChangeListener(l);
    }
    @Override public Editor edit() {return new Change();}

    private final class Change implements Editor {
        final Editor edit=legacy.edit();
        final Set<String> checkpoints=new HashSet<>();
        boolean rebuild;
        // Commit the creation token with the first saved setting, bookmark,
        // playlist or checkpoint, including edits made just before process exit.
        private void remember(String source) {
            if(source==null || media==null || legacy.contains(MediaIdentity.PREFIX+source))return;
            Map<String,VideoLibrary.Target> rows=media.get();
            VideoLibrary.Target row=rows==null?null:rows.get(source);
            if(row!=null && row.identity!=null)edit.putString(MediaIdentity.PREFIX+source,row.identity);
        }
        private Editor touch(String key) {
            remember(MediaIdentity.source(key));
            return track(key);
        }
        private Editor track(String key) {
            if(key.startsWith("position:") || key.startsWith("seen:") || key.startsWith("status:"))
                checkpoints.add(RecordImage.source(key));
            else if(RecordImage.tracked(key))rebuild=true;
            return this;
        }
        public Editor putInt(String k,int v) {edit.putInt(k,v);return touch(k);}
        public Editor putLong(String k,long v) {edit.putLong(k,v);return touch(k);}
        public Editor putFloat(String k,float v) {edit.putFloat(k,v);return touch(k);}
        public Editor putString(String k,String v) {
            if(SavedPlaylists.KEY.equals(k))MediaIdentity.playlist(v,this::remember);
            edit.putString(k,v);
            return touch(k);
        }
        public Editor putStringSet(String k,Set<String> v) {edit.putStringSet(k,v);return touch(k);}
        public Editor putBoolean(String k,boolean v) {edit.putBoolean(k,v);return touch(k);}
        public Editor remove(String k) {edit.remove(k);return track(k);}
        public Editor clear() {edit.clear();rebuild=true;return this;}
        public void apply() {publish(false);}
        public boolean commit() {return publish(true);}
        private boolean publish(boolean sync) {
            synchronized(Records.this) {
                boolean ok=true;
                if(sync)ok=edit.commit();else edit.apply();
                if((rebuild || !checkpoints.isEmpty()) && !disabled) {
                    full|=rebuild;
                    pending.addAll(checkpoints);
                    schedule();
                }
                checkpoints.clear();
                rebuild=false;
                return ok;
            }
        }
    }
}
