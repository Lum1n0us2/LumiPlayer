package kr.lumi.player;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;

import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** Original millisecond keys stay readable. Optional notes and preview references travel with them. */
final class Bookmarks {
    static final String TIMES="bookmarks:", DETAILS="bookmarkInfo:";
    static final int NAME_LIMIT=80, MEMO_LIMIT=2000;
    private static final Pattern TOKEN=Pattern.compile("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");

    static final class Mark {
        final int ms;
        final String name,memo,preview;
        Mark(int ms,String name,String memo,String preview) {
            this.ms=ms;
            this.name=name;
            this.memo=memo;
            this.preview=preview;
        }
        boolean annotated() {return !name.isEmpty() || !memo.isEmpty();}
    }

    final TreeMap<Integer,Mark> entries=new TreeMap<>();

    static Bookmarks read(SharedPreferences prefs,String id) {
        return decode(prefs.getStringSet(TIMES+id,Collections.emptySet()),
                prefs.getStringSet(DETAILS+id,Collections.emptySet()));
    }
    static Bookmarks temporary(Set<String> values) {return decode(values,values);}

    private static Bookmarks decode(Set<String> times,Set<String> notes) {
        Bookmarks result=new Bookmarks();
        for(String value:times) {
            try {
                int ms=Integer.parseInt(value);
                if(ms>=0)result.entries.put(ms,new Mark(ms,"","",""));
            } catch(NumberFormatException ignored) { /* Ignore damaged legacy entries. */ }
        }
        for(String value:notes) {
            if(value==null || !value.startsWith("["))continue;
            try {
                JSONArray row=new JSONArray(value);
                int ms=row.getInt(0);
                String token=row.optString(3);
                String name=row.getString(1),memo=row.getString(2);
                if(result.entries.containsKey(ms) && valid(name,memo))
                    result.entries.put(ms,new Mark(ms,name,memo,TOKEN.matcher(token).matches()?token:""));
            } catch(JSONException ignored) { /* Keep the timestamp even if metadata was damaged. */ }
        }
        return result;
    }

    static boolean valid(String name,String memo) {
        return name.length()<=NAME_LIMIT && memo.length()<=MEMO_LIMIT
                && name.chars().noneMatch(Character::isISOControl)
                && memo.chars().noneMatch(c->Character.isISOControl(c) && c!='\n' && c!='\t' && c!='\r');
    }

    Mark sameSecond(int ms) {
        // Multiple legacy marks may share a second. Prefer the exact one if available.
        Mark exact=entries.get(ms);
        if(exact!=null)return exact;
        Map.Entry<Integer,Mark> first=entries.ceilingEntry(ms-ms%1000);
        return first!=null && first.getKey()/1000==ms/1000?first.getValue():null;
    }

    static String loopError(boolean start,int ms,int duration,int a,int b) {
        if(ms<0 || ms>=duration)return "북마크가 영상 길이를 벗어났습니다.";
        if(!start && a<0)return "먼저 A 시작점을 지정하세요.";
        int left=start?ms:a, right=start?b:ms;
        if(right>=0 && right<left)return "B 끝점이 A 시작점보다 앞에 있습니다.";
        if(right>=0 && right-left<500)return "A와 B 사이에 0.5초 이상 간격을 두세요.";
        if(start && duration-ms<500)return "영상 끝에서 0.5초 이상 앞선 위치를 고르세요.";
        return null;
    }

    // Merging a named backup into an older time-only set can fill missing fields.
    // Never discard a local note or attach a cache token from another device.
    boolean merge(Mark incoming) {
        return mergeAt(sameSecond(incoming.ms),new Mark(incoming.ms,incoming.name,incoming.memo,""));
    }

    private boolean mergeAt(Mark old,Mark incoming) {
        if(old==null) {
            entries.put(incoming.ms,incoming);
            return true;
        }
        String name=old.name.isEmpty()?incoming.name:old.name;
        String memo=old.memo.isEmpty()?incoming.memo:old.memo;
        String preview=old.preview.isEmpty()?incoming.preview:old.preview;
        if(name.equals(old.name) && memo.equals(old.memo) && preview.equals(old.preview))return false;
        entries.put(old.ms,new Mark(old.ms,name,memo,preview));
        return true;
    }

    Set<String> times() {
        Set<String> result=new HashSet<>();
        for(Integer ms:entries.keySet())result.add(ms.toString());
        return result;
    }
    Set<String> notes() {
        Set<String> result=new HashSet<>();
        for(Mark mark:entries.values())if(mark.annotated() || !mark.preview.isEmpty())
            result.add(new JSONArray().put(mark.ms).put(mark.name).put(mark.memo).put(mark.preview).toString());
        return result;
    }
    void saveTemporary(Set<String> values) {
        values.clear();
        values.addAll(times());
        values.addAll(notes());
    }
    void stage(SharedPreferences.Editor edit,String id) {
        Set<String> notes=notes();
        if(entries.isEmpty())edit.remove(TIMES+id);
        else edit.putStringSet(TIMES+id,times());
        if(notes.isEmpty())edit.remove(DETAILS+id);
        else edit.putStringSet(DETAILS+id,notes);
    }

    static void move(SharedPreferences prefs,SharedPreferences.Editor edit,String from,String to) {
        if(!prefs.contains(TIMES+from) && !prefs.contains(DETAILS+from))return;
        edit.remove(TIMES+from).remove(DETAILS+from);
        if(to.isEmpty())return;
        Bookmarks target=read(prefs,to);
        // A local move must preserve every legacy offset and its own cached preview.
        for(Mark mark:read(prefs,from).entries.values())target.mergeAt(target.entries.get(mark.ms),mark);
        target.stage(edit,to);
    }

    static Set<String> previews(SharedPreferences prefs) {
        Set<String> refs=new HashSet<>();
        for(String key:prefs.getAll().keySet())if(key.startsWith(DETAILS)) {
            for(Mark mark:read(prefs,key.substring(DETAILS.length())).entries.values())
                if(!mark.preview.isEmpty())refs.add(mark.preview);
        }
        return refs;
    }
}
