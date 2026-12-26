package kr.lumi.player;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import android.net.Uri;
import android.os.Build;
import android.os.OperationCanceledException;
import android.provider.MediaStore;
import android.provider.MediaStore.Video.Media;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;

/** Per-volume MediaStore snapshot. Only a full video grant can populate or read the private index. */
final class MediaIndex implements AutoCloseable {
    private static final String[] COLUMNS={Media._ID,Media.DISPLAY_NAME,Media.BUCKET_DISPLAY_NAME,
            Media.SIZE,Media.DURATION,Media.DATE_MODIFIED,Media.WIDTH,Media.HEIGHT,
            Media.MIME_TYPE,Media.DATA,Media.VOLUME_NAME,Media.RELATIVE_PATH,Media.GENERATION_MODIFIED,
            Media.GENERATION_ADDED,Media.DATE_ADDED};
    private static final String[] STAMPS={Media._ID,Media.GENERATION_MODIFIED,Media.SIZE};
    private final Context context;
    private final ContentResolver resolver;
    private final File file;
    private final BooleanSupplier cancelled;
    private SQLiteDatabase db;
    private String signature;
    private int fetched;
    private final Map<String,String> versions=new HashMap<>();
    private final Map<Long,Previous> previous=new HashMap<>();

    private static final class Previous {
        final String source,volume,version;
        final long modified;
        Previous(String source,String volume,String version,long modified) {
            this.source=source;
            this.volume=volume;
            this.version=version;
            this.modified=modified;
        }
    }

    MediaIndex(Context context,BooleanSupplier cancelled) {
        this.context=context;
        this.cancelled=cancelled;
        resolver=context.getContentResolver();
        file=new File(context.getCacheDir(),"videos-v1.db");
    }

    String signature() {return signature;}
    int fetched() {return fetched;}

    // A missing row can also mean that a video became pending, trashed or inaccessible.
    static final class Delta {
        static final class Stamp {
            final long generation,bytes;
            Stamp(long generation,long bytes) {this.generation=generation;this.bytes=bytes;}
        }
        final Map<Long,Stamp> previous=new HashMap<>();
        final ArrayList<Long> changed=new ArrayList<>();
        void remember(long id,long generation,long bytes) {
            previous.put(id,new Stamp(generation,bytes));
        }
        void visit(long id,long generation,long bytes) {
            Stamp old=previous.remove(id);
            if(old==null || old.generation!=generation || old.bytes!=bytes)changed.add(id);
        }
    }

    private void check() {
        if(cancelled.getAsBoolean())throw new OperationCanceledException();
    }

    Cursor query(String access,String reusable,boolean verify,Set<String> legacy) {
        if(!access.equals("full") || Build.VERSION.SDK_INT<30) {
            // Never return a previous full library for a partial or revoked grant.
            if(file.exists())SQLiteDatabase.deleteDatabase(file);
            if(access.equals("denied"))return null;
            return direct();
        }
        try {
            Map<String,String> volumes=new TreeMap<>();
            for(String volume:MediaStore.getExternalVolumeNames(context)) {
                String version=MediaStore.getVersion(context,volume);
                if(version==null)return direct();
                volumes.put(volume,version+":"+MediaStore.getGeneration(context,volume));
            }
            signature=volumes.toString();
            if(!verify && signature.equals(reusable))return null;
            db=SQLiteDatabase.openOrCreateDatabase(file,null);
            db.execSQL("CREATE TABLE IF NOT EXISTS stamps (volume TEXT PRIMARY KEY, stamp TEXT)");
            db.beginTransaction();
            try {
                if(db.getVersion()==0)upgrade(legacy);
                Map<String,String> stored=new HashMap<>();
                try(Cursor old=db.rawQuery("SELECT volume,stamp FROM stamps",null)) {
                    while(old.moveToNext())stored.put(old.getString(0),old.getString(1));
                }
                for(String volume:stored.keySet())if(!volumes.containsKey(volume)) {
                    db.delete("videos","volume=?",new String[]{volume});
                    db.delete("stamps","volume=?",new String[]{volume});
                }
                for(Map.Entry<String,String> entry:volumes.entrySet()) {
                    check();
                    String volume=entry.getKey(),stamp=entry.getValue(),old=stored.get(volume);
                    if(verify || !stamp.equals(old))sync(volume,stamp,old);
                }
                check();
                db.setTransactionSuccessful();
            } finally {db.endTransaction();}
            return db.rawQuery("SELECT * FROM videos ORDER BY modified DESC,id",null);
        } catch(OperationCanceledException | SecurityException e) {
            throw e;
        } catch(RuntimeException unsupported) {
            // A provider may lack generation queries. Never serve a partial index.
            close();
            if(file.exists())SQLiteDatabase.deleteDatabase(file);
            signature=null;
            return direct();
        }
    }

    // The old cache stored modified generation, but not creation generation. Keep
    // just enough evidence to recognize an edit made before the app update.
    private void upgrade(Set<String> legacy) {
        try(Cursor table=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='videos'",null)) {
            if(table.moveToFirst() && !legacy.isEmpty()) {
                try(Cursor c=db.rawQuery("SELECT volume,id,bytes,generation,version FROM videos",null)) {
                    while(c.moveToNext()) {
                        check();
                        String id="m"+c.getLong(1)+"_"+c.getLong(2);
                        if(legacy.contains(id))previous.merge(c.getLong(1),
                                new Previous(id,c.getString(0),c.getString(4),c.getLong(3)),
                                (one,two)->new Previous("","","",-1));
                    }
                }
            }
        }
        db.execSQL("DROP TABLE IF EXISTS videos");
        db.execSQL("DELETE FROM stamps");
        db.execSQL("CREATE TABLE videos (id INTEGER,name TEXT,bucket TEXT,bytes INTEGER,"+
                "duration INTEGER,modified INTEGER,width INTEGER,height INTEGER,mime TEXT,raw TEXT,"+
                "volume TEXT,relative TEXT,generation INTEGER,created INTEGER,added INTEGER,"+
                "version TEXT,PRIMARY KEY(volume,id))");
        db.setVersion(1);
    }

    String previousSource(Cursor row,String volume) {
        if(db==null || previous.isEmpty())return null;
        Previous old=previous.get(row.getLong(0));
        if(old==null)return null;
        // An empty string is a known conflict. A missing hint is inconclusive.
        if(!old.volume.equals(volume) || !row.getString(15).equals(old.version)
                || old.modified>row.getLong(12))return "";
        long created=row.getLong(13);
        if(created>old.modified)return "";
        return created>0?old.source:null;
    }

    boolean indexed() {return db!=null;}
    String birth(Cursor row,String volume) {
        if(Build.VERSION.SDK_INT>=30 && volume!=null && row.getColumnCount()>=15 && row.getLong(13)>0) {
            String version;
            if(indexed())version=row.getString(15);
            else {
                if(!versions.containsKey(volume)) {
                    try {versions.put(volume,MediaStore.getVersion(context,volume));}
                    catch(RuntimeException unsupported) {versions.put(volume,null);}
                }
                version=versions.get(volume);
            }
            if(version!=null)return "g"+version+":"+row.getLong(13);
        }
        int added=Build.VERSION.SDK_INT>=30?14:Build.VERSION.SDK_INT>=29?12:10;
        return row.getColumnCount()>added && row.getLong(added)>0?"d"+row.getLong(added):null;
    }

    private Cursor direct() {
        int count=Build.VERSION.SDK_INT>=29?12:10;
        String[] projection=Build.VERSION.SDK_INT>=30?COLUMNS:Arrays.copyOf(COLUMNS,count+1);
        if(Build.VERSION.SDK_INT<30)projection[count]=Media.DATE_ADDED;
        try {
            return resolver.query(Media.EXTERNAL_CONTENT_URI,projection,null,null,Media.DATE_MODIFIED+" DESC");
        } catch(IllegalArgumentException unsupported) {
            return resolver.query(Media.EXTERNAL_CONTENT_URI,Arrays.copyOf(COLUMNS,count),null,null,
                    Media.DATE_MODIFIED+" DESC");
        }
    }

    private void sync(String volume,String stamp,String old) {
        Uri uri=Media.getContentUri(volume);
        String version=stamp.substring(0,stamp.lastIndexOf(':'));
        try(SQLiteStatement insert=db.compileStatement(
                "INSERT OR REPLACE INTO videos VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
            if(old==null || !old.substring(0,old.lastIndexOf(':')).equals(version)
                    || Long.parseLong(old.substring(old.lastIndexOf(':')+1))>Long.parseLong(stamp.substring(stamp.lastIndexOf(':')+1))) {
                db.delete("videos","volume=?",new String[]{volume});
                fetch(insert,uri,version,null,null);
            } else {
                Delta delta=new Delta();
                try(Cursor local=db.rawQuery("SELECT id,generation,bytes FROM videos WHERE volume=?",new String[]{volume})) {
                    while(local.moveToNext())delta.remember(local.getLong(0),local.getLong(1),local.getLong(2));
                }
                // A provider may report an edit before advancing its generation.
                try(Cursor current=resolver.query(uri,STAMPS,null,null,null)) {
                    if(current==null)throw new IllegalStateException("Missing media cursor");
                    while(current.moveToNext()) {
                        check();
                        delta.visit(current.getLong(0),current.getLong(1),current.getLong(2));
                    }
                }
                for(long id:delta.previous.keySet())
                    db.delete("videos","volume=? AND id=?",new String[]{volume,Long.toString(id)});
                for(int start=0;start<delta.changed.size();start+=400) {
                    check();
                    int n=Math.min(400,delta.changed.size()-start);
                    String[] args=new String[n];
                    for(int i=0;i<n;i++)args[i]=Long.toString(delta.changed.get(start+i));
                    fetch(insert,uri,version,Media._ID+" IN ("+String.join(",",Collections.nCopies(n,"?"))+")",args);
                }
            }
        }
        db.execSQL("INSERT OR REPLACE INTO stamps VALUES (?,?)",new Object[]{volume,stamp});
    }

    private void fetch(SQLiteStatement insert,Uri uri,String version,String where,String[] args) {
        try(Cursor c=resolver.query(uri,COLUMNS,where,args,null)) {
            if(c==null)throw new IllegalStateException("Missing media cursor");
            while(c.moveToNext()) {
                check();
                for(int i=0;i<COLUMNS.length;i++) {
                    if(c.isNull(i))insert.bindNull(i+1);
                    else if(c.getType(i)==Cursor.FIELD_TYPE_INTEGER)insert.bindLong(i+1,c.getLong(i));
                    else insert.bindString(i+1,c.getString(i));
                }
                insert.bindString(16,version);
                insert.executeInsert();
                fetched++;
            }
        }
    }

    @Override public void close() {
        if(db!=null){db.close();db=null;}
    }
}
