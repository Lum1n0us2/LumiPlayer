package kr.lumi.player;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.sqlite.SQLiteFullException;

import androidx.room.Room;

import org.json.JSONArray;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.SQLiteMode;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@Config(sdk=35)
public class RecordsTest {
    private final Context context=RuntimeEnvironment.getApplication();
    private LumiDatabase db;

    private Records open(SharedPreferences original,String name) {
        close();
        db=Room.databaseBuilder(context,LumiDatabase.class,name).allowMainThreadQueries().build();
        return new Records(original,()->db,Runnable::run);
    }

    @After public void close() {
        if(db!=null)db.close();
    }

    private SharedPreferences legacy(String name) {
        SharedPreferences p=context.getSharedPreferences(name,0);
        assertTrue(p.edit().putInt("position:A",12345).putInt("status:B",3)
                .putStringSet("bookmarks:A",new HashSet<>(Arrays.asList("1211","7800")))
                .putStringSet("bookmarks:B",new HashSet<>(Arrays.asList("1211"))).commit());
        return p;
    }

    private RecordImage migrate(boolean via111) throws Exception {
        String name=via111?"via111":"direct";
        SharedPreferences p=legacy(name);
        String web="{\"A\":{\"position\":12.345,\"seen\":500},\"C\":{\"position\":1.025,\"seen\":510}}";
        if(via111) {
            PlaybackHistory.upgrade(p);
            assertTrue(PlaybackHistory.importWeb(p,web));
        }
        Records r=open(p,name+".db");
        PlaybackHistory.upgrade(r);
        assertTrue(PlaybackHistory.importWeb(r,web));
        assertEquals(2,new JSONArray(Records.favorites(r,
                "{\"initial\":true,\"values\":{\"B\":true,\"C\":true,\"once_5\":true}}")).length());
        r.catalog(id->"content://test/"+id);
        assertTrue(r.usingRoom());
        assertEquals(12345,PlaybackHistory.position(r,"A"));
        assertEquals(1025,PlaybackHistory.position(r,"C"));
        assertEquals(PlaybackHistory.COMPLETE,PlaybackHistory.status(r,"B"));
        RecordImage data=RecordImage.read(db.library());
        assertEquals(3,data.videos.size());
        assertEquals(3,data.marks.size());
        assertEquals(3,data.uris.size());
        for(LumiDatabase.Video v:data.videos.values()) {
            assertNotEquals(v.id,v.source);
            assertEquals("content://test/"+v.source,data.uris.get(v.id));
        }
        assertEquals(2,Bookmarks.read(r,"A").entries.size());
        assertEquals(1,Bookmarks.read(r,"B").entries.size());
        assertFalse(r.contains("favorite:once_5"));
        return data;
    }

    @Test @Config(sdk={26,29,33,34,35})
    public void sameRecordsAcrossBothUpgradeRoutes() throws Exception {
        RecordImage direct=migrate(false);
        assertTrue(direct.matches(migrate(true)));
    }

    @Test public void interruptedTransactionAndRestartPreserveNewWrites() throws Exception {
        SharedPreferences p=legacy("old");
        Records records=open(p,"interrupt.db");
        assertTrue(records.usingRoom());
        assertTrue(PlaybackHistory.save(records,"A",25050,false));
        assertTrue(PlaybackHistory.save(records,"A",29555,false));
        assertEquals(Integer.valueOf(29555),db.library().bySource("A").position);
        RecordImage before=RecordImage.read(db.library());
        // Force a failed verification after every row was copied.
        db.getOpenHelper().getWritableDatabase().execSQL("CREATE TRIGGER break_copy AFTER INSERT ON bookmarks "+
                "BEGIN DELETE FROM bookmarks WHERE millis=1211; END");
        records.edit().putBoolean("favorite:A",true).apply();
        assertFalse(records.usingRoom());
        assertTrue(records.getBoolean("favorite:A",false));
        assertEquals(29555,PlaybackHistory.position(records,"A"));
        records.edit().putInt("position:A",31000).apply();
        records=open(p,"interrupt.db");
        assertFalse(records.usingRoom());
        db.getOpenHelper().getWritableDatabase().execSQL("DROP TRIGGER break_copy");
        assertTrue(before.matches(RecordImage.read(db.library())));
        records=open(p,"interrupt.db");
        assertTrue(records.usingRoom());
        assertTrue(records.getBoolean("favorite:A",false));
        assertEquals(31000,PlaybackHistory.position(records,"A"));
        for(int i=0;i<3;i++) {
            assertTrue(open(p,"interrupt.db").usingRoom());
            assertEquals(3,db.library().bookmarks().size());
            assertEquals(2,db.library().videos().size());
        }
    }

    @Test public void diskFullAndExitBeforeRoomCommit() {
        SharedPreferences p=legacy("storage");
        Map<String,?> old=p.getAll();
        Records full=new Records(p,()->{throw new SQLiteFullException("full");},Runnable::run);
        assertFalse(full.usingRoom());
        assertEquals(old,full.getAll());
        // Simulate process death after a service checkpoint but before a queued transaction starts.
        Records interrupted=new Records(p,()->{throw new AssertionError();},task->{});
        interrupted.edit().putInt("position:A",40123).commit();
        Records r=open(p,"storage.db");
        assertTrue(r.usingRoom());
        assertEquals(40123,PlaybackHistory.position(r,"A"));
        assertEquals(3,db.library().bookmarks().size());
        assertTrue(r.edit().putString("savedPlaylists","[[\"강의\",\"A\",\"a.mp4\",\"B\",\"b.mp4\"]]").commit());
        assertTrue(r.usingRoom());
        assertEquals(2,db.library().members().size());
        assertEquals(1,db.library().lists().size());
        assertEquals(db.library().bySource("A").id,db.library().members().get(0).videoId);
        r.catalog(id->"content://media/"+id);
        assertEquals(2,db.library().locations().size());
        r.catalog(id->null);
        assertTrue(r.usingRoom());
        assertEquals(0,db.library().locations().size());
        assertEquals(3,db.library().bookmarks().size());
    }

    @Test public void moveClearAndReturnToLegacyUi() {
        SharedPreferences p=legacy("marks");
        Records r=open(p,"marks.db");
        Bookmarks marks=Bookmarks.read(r,"A");
        marks.entries.put(8888,new Bookmarks.Mark(8888,"새 북마크","메모",""));
        SharedPreferences.Editor edit=r.edit();
        marks.stage(edit,"A");
        edit.putBoolean("favorite:A",true).apply();
        assertTrue(r.usingRoom());
        assertEquals("메모",Bookmarks.read(p,"A").entries.get(8888).memo);
        String previous=db.library().bySource("A").id;
        VideoState.move(r,"A","new");
        assertTrue(r.usingRoom());
        assertNull(db.library().bySource("A"));
        assertEquals(previous,db.library().bySource("new").id);
        assertTrue(PlaybackHistory.save(r,"A",10,false));
        assertNotEquals(previous,db.library().bySource("A").id);
        assertFalse(r.getBoolean("favorite:A",false));
        assertTrue(r.getBoolean("favorite:new",false));
        assertEquals(0,Bookmarks.read(r,"A").entries.size());
        assertTrue(PlaybackHistory.clear(r,"new"));
        r=open(p,"marks.db");
        assertTrue(r.usingRoom());
        assertEquals("새 북마크",Bookmarks.read(r,"new").entries.get(8888).name);
        assertEquals(0,PlaybackHistory.position(r,"new"));
        assertEquals(10,PlaybackHistory.position(r,"A"));
        assertEquals("[]",Records.favorites(r,"{\"values\":{\"new\":false}}"));
        assertFalse(r.contains("favorite:new"));
    }
}
