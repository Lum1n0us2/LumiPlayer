package kr.lumi.player;

import androidx.annotation.NonNull;
import androidx.room.Dao;
import androidx.room.Database;
import androidx.room.Entity;
import androidx.room.ForeignKey;
import androidx.room.Index;
import androidx.room.Insert;
import androidx.room.PrimaryKey;
import androidx.room.Query;
import androidx.room.RoomDatabase;

import java.util.List;

import static androidx.room.ForeignKey.CASCADE;

/** Private records only. A location never grants access or participates in a library query. */
@Database(entities={LumiDatabase.Video.class, LumiDatabase.Location.class,
        LumiDatabase.Bookmark.class, LumiDatabase.Playlist.class, LumiDatabase.Member.class},
        version=1,exportSchema=true)
public abstract class LumiDatabase extends RoomDatabase {
    @Entity(tableName="videos", indices=@Index(value="source",unique=true))
    public static class Video {
        @PrimaryKey @NonNull public String id="";
        @NonNull public String source="";
        public Integer position, status;
        public Long seen;
        public Boolean favorite;
        public boolean hasBookmarks,hasDetails;
    }

    @Entity(tableName="locations", foreignKeys=@ForeignKey(entity=Video.class,
            parentColumns="id",childColumns="videoId",onDelete=CASCADE))
    public static class Location {
        @PrimaryKey @NonNull public String videoId="";
        @NonNull public String uri="";
    }

    @Entity(tableName="bookmarks",primaryKeys={"videoId","millis"},
            foreignKeys=@ForeignKey(entity=Video.class,parentColumns="id",childColumns="videoId",onDelete=CASCADE))
    public static class Bookmark {
        @NonNull public String videoId="";
        public int millis;
        // Exact v2 JSON tuple, including the optional reference to an expendable preview.
        public String details;
    }

    @Entity(tableName="playlists")
    public static class Playlist {
        @PrimaryKey public int number;
        @NonNull public String name="";
    }

    @Entity(tableName="members",primaryKeys={"playlist","ordinal"},indices=@Index("videoId"),
            foreignKeys={@ForeignKey(entity=Playlist.class,parentColumns="number",childColumns="playlist",onDelete=CASCADE),
                    @ForeignKey(entity=Video.class,parentColumns="id",childColumns="videoId",onDelete=CASCADE)})
    public static class Member {
        public int playlist,ordinal;
        @NonNull public String videoId="", title="";
    }

    @Dao
    public interface Library {
        @Query("SELECT * FROM videos") List<Video> videos();
        @Query("SELECT * FROM locations") List<Location> locations();
        @Query("SELECT * FROM bookmarks") List<Bookmark> bookmarks();
        @Query("SELECT * FROM playlists ORDER BY number") List<Playlist> lists();
        @Query("SELECT * FROM members ORDER BY playlist, ordinal") List<Member> members();
        @Query("SELECT * FROM videos WHERE source=:source") Video bySource(String source);
        @Insert void insertVideos(List<Video> videos);
        @Insert void insertLocations(List<Location> locations);
        @Insert void insertMarks(List<Bookmark> marks);
        @Insert void insertLists(List<Playlist> lists);
        @Insert void insertMembers(List<Member> members);
        @Query("DELETE FROM videos") void clearVideos();
        @Query("DELETE FROM playlists") void clearLists();
        @Query("DELETE FROM locations") void clearLocations();
        @Query("UPDATE videos SET position=:position, status=:status, seen=:seen WHERE source=:source")
        int checkpoint(String source,Integer position,Integer status,Long seen);
    }

    public abstract Library library();
}
