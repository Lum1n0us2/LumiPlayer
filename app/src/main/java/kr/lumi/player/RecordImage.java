package kr.lumi.player;

import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import kr.lumi.player.LumiDatabase.*;

/** Lossless conversion between 1.x keys and the relational rows. Never guess a match by file name. */
final class RecordImage {
    static final String ID="recordId:";
    private static final String[] PREFIXES={"position:","status:","seen:","favorite:",Bookmarks.TIMES,Bookmarks.DETAILS};
    final Map<String,Video> videos=new HashMap<>();
    final Map<String,String> uris=new HashMap<>();
    final List<Bookmark> marks=new ArrayList<>();
    final List<Playlist> playlists=new ArrayList<>();
    final List<Member> members=new ArrayList<>();

    static String source(String key) {
        for(String prefix:PREFIXES)if(key.startsWith(prefix))return key.substring(prefix.length());
        return null;
    }

    static boolean tracked(String key) {
        return key.equals(SavedPlaylists.KEY) || key.startsWith(ID) || source(key)!=null;
    }

    static String initialId(String source) {
        return UUID.nameUUIDFromBytes(("lumi:v1:"+source).getBytes(StandardCharsets.UTF_8)).toString();
    }

    // Keep the internal id on a provider-confirmed move. A reused URI at the old
    // address must never take over the identity or the records of the moved file.
    static void move(SharedPreferences prefs,SharedPreferences.Editor out,String from,String to) {
        String id=prefs.getString(ID+from,null);
        if(!to.isEmpty())out.putString(ID+to,id==null?initialId(from):id);
        out.putString(ID+from,UUID.randomUUID().toString());
        if(prefs.contains("favorite:"+from)) {
            if(!to.isEmpty() && prefs.getBoolean("favorite:"+from,false))out.putBoolean("favorite:"+to,true);
            out.remove("favorite:"+from);
        }
    }

    private static void check(boolean valid) {
        if(!valid)throw new IllegalStateException("Inconsistent video records");
    }

    private Video video(Map<String,?> raw,String key) {
        check(PlaybackHistory.recordId(key,false)!=null && key.indexOf('/')<0);
        return videos.computeIfAbsent(key,source->{
            Video v=new Video();
            v.id=raw.containsKey(ID+source)?(String)raw.get(ID+source):initialId(source);
            v.source=source;
            v.position=(Integer)raw.get("position:"+source);
            v.status=(Integer)raw.get("status:"+source);
            v.seen=(Long)raw.get("seen:"+source);
            v.favorite=(Boolean)raw.get("favorite:"+source);
            v.hasBookmarks=raw.containsKey(Bookmarks.TIMES+source);
            v.hasDetails=raw.containsKey(Bookmarks.DETAILS+source);
            return v;
        });
    }

    static RecordImage from(Map<String,?> raw,Function<String,String> locate) {
        RecordImage result=new RecordImage();
        for(String key:raw.keySet()) {
            String source=source(key);
            if(source!=null)result.video(raw,source);
        }
        try {
            Object saved=raw.get(SavedPlaylists.KEY);
            JSONArray lists=new JSONArray(saved==null?"[]":(String)saved);
            for(int i=0;i<lists.length();i++) {
                JSONArray row=lists.getJSONArray(i);
                check(row.length()%2==1);
                Playlist list=new Playlist();
                list.number=i;
                list.name=row.getString(0);
                result.playlists.add(list);
                Set<String> seen=new HashSet<>();
                for(int j=1;j<row.length();j+=2) {
                    Member slot=new Member();
                    slot.playlist=i;
                    slot.ordinal=j/2;
                    slot.videoId=result.video(raw,row.getString(j)).id;
                    slot.title=row.getString(j+1);
                    check(seen.add(slot.videoId));
                    result.members.add(slot);
                }
            }
            Set<String> ids=new HashSet<>();
            for(Video v:result.videos.values()) {
                check(ids.add(v.id) && !v.id.isEmpty());
                String uri=locate.apply(v.source);
                if(uri!=null)result.uris.put(v.id,uri);
                Map<Integer,Bookmark> points=new HashMap<>();
                if(v.hasBookmarks)for(Object time:(Set<?>)raw.get(Bookmarks.TIMES+v.source)) {
                    Bookmark mark=new Bookmark();
                    mark.videoId=v.id;
                    mark.millis=Integer.parseInt((String)time);
                    check(mark.millis>=0 && points.put(mark.millis,mark)==null);
                    result.marks.add(mark);
                }
                if(v.hasDetails)for(Object detail:(Set<?>)raw.get(Bookmarks.DETAILS+v.source)) {
                    JSONArray note=new JSONArray((String)detail);
                    Bookmark point=points.get(note.getInt(0));
                    check(point!=null && point.details==null);
                    point.details=(String)detail;
                }
            }
        } catch(JSONException invalid) {throw new IllegalStateException(invalid);}
        // A malformed legacy set must cause a fallback, never a partial import.
        Map<String,Object> restored=result.values();
        for(String key:raw.keySet())if(source(key)!=null || SavedPlaylists.KEY.equals(key))
            check(raw.get(key).equals(restored.get(key)));
        return result;
    }

    static RecordImage read(Library dao) {
        RecordImage image=new RecordImage();
        for(Video video:dao.videos())check(image.videos.put(video.source,video)==null);
        for(Location l:dao.locations())check(image.uris.put(l.videoId,l.uri)==null);
        image.marks.addAll(dao.bookmarks());
        image.playlists.addAll(dao.lists());
        image.members.addAll(dao.members());
        return image;
    }

    private static void put(Map<String,Object> out,String key,Object value) {
        if(value!=null)out.put(key,value);
    }

    Map<String,Object> values() {
        Map<String,Object> out=new HashMap<>();
        Map<String,String> sources=new HashMap<>();
        Map<String,Set<String>> times=new HashMap<>(),details=new HashMap<>();
        for(Video v:videos.values()) {
            check(sources.put(v.id,v.source)==null);
            put(out,"position:"+v.source,v.position);
            put(out,"seen:"+v.source,v.seen);
            put(out,"status:"+v.source,v.status);
            put(out,"favorite:"+v.source,v.favorite);
            if(v.hasBookmarks)times.put(v.id,new HashSet<>());
            if(v.hasDetails)details.put(v.id,new HashSet<>());
        }
        for(Bookmark b:marks) {
            check(times.containsKey(b.videoId) && times.get(b.videoId).add(String.valueOf(b.millis)));
            if(b.details!=null)check(details.containsKey(b.videoId) && details.get(b.videoId).add(b.details));
        }
        times.forEach((id,set)->out.put(Bookmarks.TIMES+sources.get(id),set));
        details.forEach((id,set)->out.put(Bookmarks.DETAILS+sources.get(id),set));
        List<JSONArray> rows=new ArrayList<>();
        for(Playlist list:playlists) {
            check(list.number==rows.size());
            rows.add(new JSONArray().put(list.name));
        }
        for(Member m:members) {
            JSONArray row=rows.get(m.playlist);
            check(row.length()==2*m.ordinal+1 && sources.containsKey(m.videoId));
            row.put(sources.get(m.videoId)).put(m.title);
        }
        out.put(SavedPlaylists.KEY,new JSONArray(rows).toString());
        return out;
    }

    boolean matches(RecordImage other) {
        if(videos.size()!=other.videos.size() || marks.size()!=other.marks.size()
                || playlists.size()!=other.playlists.size() || members.size()!=other.members.size()
                || !uris.equals(other.uris))return false;
        for(Video v:videos.values()) {
            Video copy=other.videos.get(v.source);
            if(copy==null || !v.id.equals(copy.id))return false;
        }
        return values().equals(other.values());
    }

    List<Location> locations() {
        List<Location> items=new ArrayList<>(uris.size());
        uris.forEach((id,uri)->{
            Location loc=new Location();
            loc.videoId=id;
            loc.uri=uri;
            items.add(loc);
        });
        return items;
    }

    void write(Library dao) {
        dao.clearLists();
        dao.clearVideos();
        dao.insertVideos(new ArrayList<>(videos.values()));
        dao.insertLocations(locations());
        dao.insertMarks(marks);
        dao.insertLists(playlists);
        dao.insertMembers(members);
    }
}
