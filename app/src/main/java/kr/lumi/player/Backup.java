package kr.lumi.player;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Versioned local backup. Preview never writes. The owner commits the validated plan once. */
final class Backup {
    static final int SETTINGS=1,FAVORITES=2,BOOKMARKS=4,PLAYLISTS=8,HISTORY=16;
    static final int ALL=SETTINGS|FAVORITES|BOOKMARKS|PLAYLISTS|HISTORY;
    static final int MAX_BYTES=8*1024*1024;
    private static final String FORMAT="LumiPlayer";
    private static final int VERSION=3;
    private static final String[] SECTIONS={"settings","favorites","bookmarks","playlists","history"};
    static final Pattern REFERENCE=Pattern.compile("[a-f0-9]{64}");
    private static final char[] HEX="0123456789abcdef".toCharArray();

    private Backup() {}

    static final class Plan {
        int added,duplicates,unlinked;
        final int mask;
        final BackupLinks links;
        final JSONObject web=new JSONObject();
        private final Map<String,Object> changes=new HashMap<>();

        private Plan(int mask,Map<String,String> choices) throws JSONException {
            this.mask=mask;
            links=new BackupLinks(choices);
            web.put("preferences",new JSONObject()).put("video-state",new JSONObject());
        }

        void stage(String key,Object value) {changes.put(key,value);}

        void apply(SharedPreferences.Editor editor) {
            changes.forEach((key,value)->write(editor,key,value));
        }

        void rollback(SharedPreferences.Editor editor,Map<String,?> before) {
            for(String key:changes.keySet())write(editor,key,before.get(key));
        }

        @SuppressWarnings("unchecked") // SharedPreferences supports only sets of strings.
        private static void write(SharedPreferences.Editor editor,String key,Object value) {
            if(value==null)editor.remove(key);
            else if(value instanceof Boolean b)editor.putBoolean(key,b);
            else if(value instanceof String s)editor.putString(key,s);
            else if(value instanceof Float f)editor.putFloat(key,f);
            else if(value instanceof Integer i)editor.putInt(key,i);
            else if(value instanceof Long l)editor.putLong(key,l);
            else editor.putStringSet(key,(Set<String>)value);
        }
    }

    static String digest(String text) {
        byte[] bytes;
        try {bytes=MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));}
        catch(NoSuchAlgorithmException unavailable) {throw new IllegalStateException(unavailable);}
        char[] result=new char[bytes.length*2];
        for(int i=0;i<bytes.length;i++) {
            result[2*i]=HEX[(bytes[i]&255)>>>4];
            result[2*i+1]=HEX[bytes[i]&15];
        }
        return new String(result);
    }

    // Only an exact fingerprint can link automatically. Never serialize paths or URIs.
    static final class Catalog {
        final Set<String> exported=new HashSet<>();
        final Map<String,String> refs=new HashMap<>();
        final Map<String,JSONObject> rows=new HashMap<>();
        Catalog(JSONArray library) throws JSONException {
            Set<String> ambiguous=new HashSet<>();
            for(int i=0;i<library.length();i++) {
                JSONObject row=library.getJSONObject(i);
                String id=row.optString("id"),name=row.optString("name");
                if(id.isEmpty() || id.startsWith("once_") || id.startsWith("missing_")
                        || id.contains(":") || id.contains("/") || name.isEmpty() || row.has("group"))continue;
                if(ambiguous.contains(id))continue;
                if(refs.containsKey(id)) {
                    ambiguous.add(id);
                    rows.remove(refs.remove(id));
                    continue;
                }
                String ref=digest(new JSONArray().put(id).put(row.optString("path",row.optString("folder")+"/"))
                        .put(name).put(row.optLong("size",-1)).put(row.optLong("modified"))
                        .put(Math.round(row.optDouble("duration",0)*1000)).toString());
                refs.put(id,ref);
                rows.put(ref,row);
            }
        }
        String include(String ref) {
            exported.add(ref);
            return ref;
        }

        JSONObject find(Object value,Set<String> seen,Plan plan) {
            require(value instanceof String && REFERENCE.matcher((String)value).matches() && seen.add((String)value));
            return plan.links.resolve((String)value,rows);
        }
    }

    static String export(SharedPreferences options,JSONArray libraryRows,JSONObject web,int mask) throws Exception {
        require(mask>0 && (mask&~ALL)==0);
        JSONObject data=new JSONObject();
        if((mask&SETTINGS)!=0)data.put("settings",BackupSettings.collect(options,web));
        JSONArray favorites=new JSONArray(),bookmarks=new JSONArray(),history=new JSONArray();
        Catalog catalog=new Catalog(mask==SETTINGS?new JSONArray():libraryRows);
        JSONObject state=web.optJSONObject("video-state");
        for(Map.Entry<String,String> entry:catalog.refs.entrySet()) {
            String id=entry.getKey(),ref=entry.getValue();
            if((mask&FAVORITES)!=0 && (options.getBoolean("favorite:"+id,false)
                    || !options.getBoolean("favoritesImported",false) && state!=null && state.optJSONObject(id)!=null
                    && Boolean.TRUE.equals(state.optJSONObject(id).opt("favorite"))))favorites.put(catalog.include(ref));
            if((mask&BOOKMARKS)!=0 && options.contains(Bookmarks.TIMES+id)) {
                JSONArray values=new JSONArray();
                for(Bookmarks.Mark mark:Bookmarks.read(options,id).entries.values()) {
                    if(mark.annotated()) {
                        values.put(new JSONArray().put(mark.ms).put(mark.name).put(mark.memo));
                    } else values.put(mark.ms);
                }
                if(values.length()>0)bookmarks.put(new JSONArray().put(catalog.include(ref)).put(values));
            }
            if((mask&HISTORY)!=0) {
                int status=PlaybackHistory.status(options,id);
                long seen=options.getLong("seen:"+id,0);
                if(seen<0 || seen>253402300799999L)seen=0;
                if(seen>0 || status!=PlaybackHistory.UNPLAYED)
                    history.put(new JSONArray().put(catalog.include(ref)).put(PlaybackHistory.position(options,id)).put(seen).put(status));
            }
        }
        if((mask&FAVORITES)!=0)data.put("favorites",favorites);
        if((mask&BOOKMARKS)!=0)data.put("bookmarks",bookmarks);
        if((mask&PLAYLISTS)!=0) {
            JSONArray playlists=new JSONArray();
            for(var entry:SavedPlaylists.portableNames(SavedPlaylists.read(options)).entrySet()) {
                SavedPlaylists.Playlist list=entry.getValue();
                JSONArray entries=new JSONArray();
                for(String id:list.titles.keySet())if(catalog.refs.containsKey(id))entries.put(catalog.include(catalog.refs.get(id)));
                // Keep a genuinely empty list, but never expose the name of a list
                // whose only members were filtered out by privacy or access rules.
                if(entries.length()>0 || list.titles.isEmpty())
                    playlists.put(new JSONArray().put(entry.getKey()).put(entries));
            }
            data.put("playlists",playlists);
        }
        if((mask&HISTORY)!=0)data.put("history",history);
        // Expose hints only for videos actually included in the selected sections.
        if(!catalog.exported.isEmpty()) {
            JSONArray hints=new JSONArray();
            for(String ref:catalog.exported)hints.put(BackupLinks.hint(ref,catalog.rows.get(ref)));
            data.put("hints",hints);
        }
        String text=envelope(data,catalog.exported.isEmpty()?1:VERSION);
        checkBounds(text);
        return text;
    }

    private static String envelope(JSONObject data,int version) throws JSONException {
        String payload=version==1?data.toString():version+"\n"+data;
        return new JSONObject().put("format",FORMAT).put("version",version).put("data",data)
                .put("sha256",digest(payload)).toString();
    }

    // Android's JSONTokener accepts comments, duplicate keys, trailing garbage and
    // unbounded recursion. Limit work before parsing; accept only the exact format we write.
    private static void checkBounds(String text) {
        require(text!=null && text.length()<=MAX_BYTES && text.getBytes(StandardCharsets.UTF_8).length<=MAX_BYTES);
        int depth=0,items=0;
        boolean quoted=false;
        for(int i=0;i<text.length();i++) {
            char ch=text.charAt(i);
            if(ch=='"')quoted=!quoted;
            else if(quoted) {
                if(ch=='\\')i++;
            } else if(ch=='{' || ch=='[') {
                require(++depth<=8 && ++items<=300000);
            } else if(ch=='}' || ch==']')require(--depth>=0);
            else if(ch==',')require(++items<=300000);
            else require(ch!='/' && ch!='#' && ch!=39);
        }
        require(!quoted && depth==0);
    }

    static Plan preview(SharedPreferences options,JSONArray libraryRows,JSONObject web,String text) throws Exception {
        return preview(options,libraryRows,web,text,Collections.emptyMap());
    }

    static Plan preview(SharedPreferences options,JSONArray libraryRows,JSONObject web,String text,
                        Map<String,String> choices) throws Exception {
        checkBounds(text);
        JSONObject file=new JSONObject(text);
        require(FORMAT.equals(file.opt("format")));
        if(!(file.opt("version") instanceof Integer version) || (version<1 || version>VERSION))
            throw new IllegalArgumentException("지원하지 않는 백업 버전입니다.");
        JSONObject data=file.getJSONObject("data");
        require(envelope(data,version).equals(text));
        int mask=0;
        for(int i=0;i<SECTIONS.length;i++)if(data.has(SECTIONS[i]))mask|=1<<i;
        require(mask!=0 && Integer.bitCount(mask)+(version>=3?1:0)==data.length());
        Plan plan=new Plan(mask,choices);
        if((mask&SETTINGS)!=0)BackupSettings.preview(options,web,data.getJSONObject("settings"),plan);
        Catalog catalog=new Catalog(mask==SETTINGS?new JSONArray():libraryRows);
        if((mask&FAVORITES)!=0) {
            JSONObject state=web.optJSONObject("video-state");
            JSONArray entries=data.getJSONArray("favorites");
            Set<String> seen=new HashSet<>();
            for(int i=0;i<entries.length();i++) {
                JSONObject video=catalog.find(entries.get(i),seen,plan);
                BackupLinks.Source source=plan.links.missing.get(entries.getString(i));
                if(source!=null)source.favorite=true;
                if(video==null){plan.unlinked++;continue;}
                String id=video.getString("id");
                JSONObject existing=state==null?null:state.optJSONObject(id);
                if(options.getBoolean("favorite:"+id,false) || (!options.getBoolean("favoritesImported",false)
                        && existing!=null && Boolean.TRUE.equals(existing.opt("favorite"))))plan.duplicates++;
                else {
                    plan.stage("favorite:"+id,true);
                    plan.web.getJSONObject("video-state").put(id,new JSONObject().put("favorite",true));
                    plan.added++;
                }
            }
        }
        if((mask&BOOKMARKS)!=0)mergeMarks(options,catalog,data.getJSONArray("bookmarks"),plan,version);
        if((mask&PLAYLISTS)!=0)mergeLists(options,catalog,data.getJSONArray("playlists"),plan,version);
        if((mask&HISTORY)!=0)mergeHistory(options,catalog,data.getJSONArray("history"),plan);
        plan.links.validate(version>=3?data.getJSONArray("hints"):null,catalog.rows);
        return plan;
    }

    private static void mergeMarks(SharedPreferences options,Catalog catalog,JSONArray entries,
                                   Plan plan,int version) throws JSONException {
        Set<String> seen=new HashSet<>();
        for(int i=0;i<entries.length();i++) {
            JSONArray row=entries.getJSONArray(i);
            require(row.length()==2);
            JSONObject video=catalog.find(row.get(0),seen,plan);
            BackupLinks.Source source=plan.links.missing.get(row.getString(0));
            JSONArray values=row.getJSONArray(1);
            require(values.length()>0);
            String id=video==null?null:video.getString("id");
            Bookmarks marks=id==null?null:Bookmarks.read(options,id);
            boolean changed=false;
            int previous=-1,addedSecond=-1;
            for(int j=0;j<values.length();j++) {
                Object value=values.get(j);
                String name="",memo="";
                if(value instanceof JSONArray fields) {
                    require(version>=2 && fields.length()==3 && fields.get(1) instanceof String
                            && fields.get(2) instanceof String);
                    name=fields.getString(1);
                    memo=fields.getString(2);
                    require(Bookmarks.valid(name,memo) && (!name.isEmpty() || !memo.isEmpty()));
                    value=fields.get(0);
                }
                int ms=(int)integer(value,0,Integer.MAX_VALUE);
                require(ms>previous);
                previous=ms;
                if(source!=null) {
                    source.marks++;
                    if(source.mark.isEmpty() && !name.isEmpty())source.mark=name;
                }
                if(marks==null){plan.unlinked++;continue;}
                // Merge even a repeated offset so it can supply missing notes.
                boolean enriched=marks.merge(new Bookmarks.Mark(ms,name,memo,""));
                if(!enriched || addedSecond==ms/1000)plan.duplicates++;
                else {plan.added++;addedSecond=ms/1000;changed=true;}
            }
            if(changed) {
                plan.stage(Bookmarks.TIMES+id,marks.times());
                Set<String> notes=marks.notes();
                if(!notes.isEmpty())plan.stage(Bookmarks.DETAILS+id,notes);
            }
        }
    }

    private static void mergeLists(SharedPreferences options,Catalog catalog,JSONArray entries,Plan plan,int version) throws JSONException {
        boolean changed=false;
        List<SavedPlaylists.Playlist> lists=SavedPlaylists.read(options);
        List<String> legacy=version<3?SavedPlaylists.legacyNames(entries):null;
        Map<String,SavedPlaylists.Playlist> existing=new HashMap<>();
        SavedPlaylists.portableNames(lists).forEach((name,list)->existing.put(LibrarySelection.normalized(name),list));
        Set<String> names=new HashSet<>();
        for(int i=0;i<entries.length();i++) {
            JSONArray row=entries.getJSONArray(i);
            require(row.length()==2 && row.get(0) instanceof String);
            String name=legacy==null?row.getString(0):legacy.get(i),key=LibrarySelection.normalized(name);
            JSONArray members=row.getJSONArray(1);
            require(SavedPlaylists.validName(name) && names.add(key));
            SavedPlaylists.Playlist list=existing.get(key);
            if(members.length()==0) {
                if(list!=null)plan.duplicates++;
                else {
                    lists.add(new SavedPlaylists.Playlist(name));
                    changed=true;
                    plan.added++;
                }
                continue;
            }
            Set<String> seen=new HashSet<>();
            for(int j=0;j<members.length();j++) {
                JSONObject video=catalog.find(members.get(j),seen,plan);
                BackupLinks.Source source=plan.links.missing.get(members.getString(j));
                if(source!=null && source.playlist.isEmpty())source.playlist=name+" · "+(j+1)+"번째";
                if(video==null){plan.unlinked++;continue;}
                if(list==null) {
                    list=new SavedPlaylists.Playlist(name);
                    lists.add(list);
                }
                if(list.titles.putIfAbsent(video.getString("id"),video.getString("name"))!=null)plan.duplicates++;
                else {changed=true;plan.added++;}
            }
        }
        if(changed)plan.stage(SavedPlaylists.KEY,SavedPlaylists.encode(lists));
    }

    private static void mergeHistory(SharedPreferences options,Catalog catalog,JSONArray entries,Plan plan) throws JSONException {
        Set<String> seen=new HashSet<>();
        for(int i=0;i<entries.length();i++) {
            JSONArray row=entries.getJSONArray(i);
            require(row.length()==4);
            JSONObject video=catalog.find(row.get(0),seen,plan);
            BackupLinks.Source source=plan.links.missing.get(row.getString(0));
            long position=integer(row.get(1),0,Integer.MAX_VALUE);
            if(source!=null)source.position=position;
            long date=integer(row.get(2),0,253402300799999L);
            int status=(int)integer(row.get(3),PlaybackHistory.UNPLAYED,PlaybackHistory.COMPLETE);
            require(position==0 || status==PlaybackHistory.IN_PROGRESS);
            require(status!=PlaybackHistory.UNPLAYED || date>0);
            if(video==null){plan.unlinked++;continue;}
            String id=video.getString("id");
            long local=options.getLong("seen:"+id,0);
            if(local>=date && (local>0 || PlaybackHistory.status(options,id)!=PlaybackHistory.UNPLAYED))plan.duplicates++;
            else {
                plan.stage("position:"+id,(int)position);
                plan.stage("status:"+id,status);
                plan.stage("seen:"+id,date);
                plan.added++;
            }
        }
    }

    static long integer(Object value,long min,long max) {
        require(value instanceof Integer || value instanceof Long);
        long number=((Number)value).longValue();
        require(number>=min && number<=max);
        return number;
    }
    static void require(boolean valid) {
        if(!valid)throw new IllegalArgumentException("백업 파일의 형식이나 내용이 올바르지 않습니다.");
    }
}
