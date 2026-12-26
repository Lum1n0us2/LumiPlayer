package kr.lumi.player;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.provider.MediaStore.Video.Media;

import androidx.room.Room;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.Implementation;

import java.io.File;
import java.util.Set;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class MediaIdentityTest {
    public static class Videos extends ContentProvider {
        long rowId=37,bytes=1000,added=2300;
        String volume="external_primary";
        boolean hidden;
        @Override public boolean onCreate() {return true;}
        @Override public Cursor query(Uri uri,String[] projection,String where,String[] args,String sort) {
            MatrixCursor cursor=new MatrixCursor(projection);
            MatrixCursor.RowBuilder row=cursor.newRow();
            for(String key:projection)row.add(switch(key) {
                case Media._ID -> rowId;
                case Media.SIZE -> bytes;
                case Media.DISPLAY_NAME -> hidden?".clip.mp4":"clip.mp4";
                case Media.DATE_MODIFIED -> 6000;
                case Media.DATE_ADDED,Media.GENERATION_ADDED -> added;
                case Media.GENERATION_MODIFIED -> 8000;
                case Media.VOLUME_NAME -> volume;
                case Media.RELATIVE_PATH -> "Movies/";
                case Media.DATA -> "/storage/emulated/0/Movies/clip.mp4";
                case Media.DURATION -> 31000;
                case Media.MIME_TYPE -> "video/mp4";
                default -> null;
            });
            return cursor;
        }
        @Override public Uri insert(Uri u,ContentValues v) {throw new UnsupportedOperationException();}
        @Override public int delete(Uri u,String selection,String[] args) {throw new UnsupportedOperationException();}
        @Override public int update(Uri u,ContentValues v,String s,String[] args) {throw new UnsupportedOperationException();}
        @Override public String getType(Uri u) {return "video/mp4";}
    }

    private final Context app=RuntimeEnvironment.getApplication();
    private LumiDatabase database;
    private Records prefs;

    // Each provider has its own app lifetime. Finish every Room write and close
    // the database before Robolectric tears that environment down.
    @Before public void open() {
        database=Room.inMemoryDatabaseBuilder(app,LumiDatabase.class).allowMainThreadQueries().build();
        prefs=new Records(app.getSharedPreferences("identity",0),()->database,Runnable::run);
        assertTrue(prefs.usingRoom());
    }
    @After public void close() {
        if(database!=null)database.close();
    }

    private JSONArray scan(VideoLibrary library,String grant) throws Exception {
        return library.scan(grant,null,new ListFilter(false,false),true,()->false);
    }
    private JSONObject read(VideoLibrary library) throws Exception {
        return scan(library,Build.VERSION.SDK_INT>=34?"limited":"full").getJSONObject(0);
    }

    @Test @Config(sdk={26,29,35})
    public void editsKeepRecordsAndRefreshThumbnailsWithoutRevivingRevokedRows() throws Exception {
        Videos provider=Robolectric.setupContentProvider(Videos.class,MediaStore.AUTHORITY);
        String id="m37_1000";
        prefs.edit().putInt("position:"+id,15200).putBoolean("favorite:"+id,true)
                .putStringSet("bookmarks:"+id,Set.of("2000")).apply();
        VideoLibrary library=new VideoLibrary(app,prefs);
        JSONObject before=read(library);
        assertEquals(id,before.getString("id"));
        provider.bytes=5000;
        JSONObject after=read(library);
        assertEquals(id,after.getString("id"));
        assertEquals(5000,after.getLong("size"));
        assertNotEquals(before.getString("thumb"),after.getString("thumb"));
        assertTrue(library.listed(id));
        provider.hidden=true;
        assertEquals(0,scan(library,"limited").length());
        assertFalse(library.listed(id));
        provider.hidden=false;
        assertEquals(0,scan(library,"denied").length());
        assertNull(library.find(id));
        assertEquals(id,read(new VideoLibrary(app,prefs)).getString("id"));
        assertTrue(prefs.getBoolean("favorite:"+id,false));
        assertTrue(Bookmarks.read(prefs,id).entries.containsKey(2000));
        assertEquals(15200,PlaybackHistory.position(prefs,id));
        provider.bytes=1000;
        provider.added++;
        String replacement=read(library).getString("id");
        assertNotEquals(id,replacement);
        assertEquals(0,PlaybackHistory.position(prefs,replacement));
    }

    @Test public void firstCheckpointBindsOnlySavedVideosAndSeparatesVolumes() throws Exception {
        Videos provider=Robolectric.setupContentProvider(Videos.class,MediaStore.AUTHORITY);
        provider.rowId=38;
        provider.bytes=997;
        VideoLibrary library=new VideoLibrary(app,prefs);
        String id=read(library).getString("id");
        assertFalse(prefs.contains(MediaIdentity.PREFIX+id));
        PlaybackHistory.save(prefs,id,9300,false);
        assertTrue(prefs.contains(MediaIdentity.PREFIX+id));
        provider.volume="other";
        assertNotEquals(id,read(library).getString("id"));
        provider.volume="external_primary";
        provider.bytes=990;
        assertEquals(id,read(new VideoLibrary(app,prefs)).getString("id"));
    }

    @Implements(MediaStore.class)
    public static class Volumes {
        @Implementation public static Set<String> getExternalVolumeNames(Context context) {
            return Set.of("external_primary");
        }
        @Implementation public static String getVersion(Context context,String volume) {return "snapshot";}
        @Implementation public static long getGeneration(Context context,String volume) {return 9000;}
    }

    @Test @Config(shadows=Volumes.class)
    public void fullIndexUpgradeRecognizesEarlierEditThenChecksActualSize() throws Exception {
        Videos provider=Robolectric.setupContentProvider(Videos.class,MediaStore.AUTHORITY);
        provider.rowId=39;
        provider.bytes=5800;
        String id="m39_2000";
        prefs.edit().putInt("position:"+id,13500).apply();
        File cache=oldIndex(39);
        VideoLibrary library=new VideoLibrary(app,prefs);
        JSONObject first=scan(library,"full").getJSONObject(0);
        assertEquals(id,first.getString("id"));
        assertEquals(5800,first.getLong("size"));
        assertEquals(13500,PlaybackHistory.position(prefs,id));
        assertTrue(cache.isFile());
        provider.bytes=6700;
        JSONObject second=scan(library,"full").getJSONObject(0);
        assertEquals(id,second.getString("id"));
        assertEquals(6700,second.getLong("size"));
        assertNotEquals(first.getString("thumb"),second.getString("thumb"));
        assertEquals(id,scan(library,"limited").getJSONObject(0).getString("id"));
        assertFalse(cache.exists());
    }

    private File oldIndex(int row) {
        File cache=new File(app.getCacheDir(),"videos-v1.db");
        try(SQLiteDatabase old=SQLiteDatabase.openOrCreateDatabase(cache,null)) {
            old.execSQL("CREATE TABLE stamps(volume TEXT PRIMARY KEY,stamp TEXT)");
            old.execSQL("INSERT INTO stamps VALUES ('external_primary','snapshot:7000')");
            old.execSQL("CREATE TABLE videos(id INTEGER,name TEXT,bucket TEXT,bytes INTEGER,"+
                    "duration INTEGER,modified INTEGER,width INTEGER,height INTEGER,mime TEXT,raw TEXT,"+
                    "volume TEXT,relative TEXT,generation INTEGER,version TEXT,PRIMARY KEY(volume,id))");
            old.execSQL("INSERT INTO videos(id,bytes,volume,generation,version) VALUES"+
                    "(?,2000,'external_primary',5200,'snapshot')",new Object[]{row});
        }
        return cache;
    }

    @Test @Config(shadows=Volumes.class)
    public void rejectedLegacyMatchStaysRejectedAfterRebuildingCache() throws Exception {
        Videos provider=Robolectric.setupContentProvider(Videos.class,MediaStore.AUTHORITY);
        provider.rowId=40;
        provider.bytes=2000;
        provider.added=7500;
        String old="m40_2000";
        prefs.edit().putInt("position:"+old,15900).apply();
        oldIndex(40);
        String replacement=scan(new VideoLibrary(app,prefs),"full").getJSONObject(0).getString("id");
        assertNotEquals(old,replacement);
        assertEquals(replacement,scan(new VideoLibrary(app,prefs),"full").getJSONObject(0).getString("id"));
        assertEquals(15900,PlaybackHistory.position(prefs,old));
        assertEquals(0,PlaybackHistory.position(prefs,replacement));
    }
}
