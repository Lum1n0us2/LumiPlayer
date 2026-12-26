package kr.lumi.player;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static kr.lumi.player.Backup.integer;
import static kr.lumi.player.Backup.require;

/** One decision per backup video, shared by every section. Never persist a manual
 * mapping or use a suggestion to authorize restoration. Both ends are fingerprints. */
final class BackupLinks {
    static final class Source {
        final String ref;
        final int number;
        String nameHash,playlist="",mark="",selected="";
        long size=-1,duration,position=-1;
        int marks;
        boolean favorite;

        Source(String ref,int number) {
            this.ref=ref;
            this.number=number;
        }
    }

    static final class Candidate {
        final String ref,name,path,search;
        final long size,duration;
        final int score;
        Candidate(String ref,JSONObject row,Source source) {
            this.ref=ref;
            name=row.optString("name");
            path=row.optString("path",row.optString("folder"));
            size=row.optLong("size",-1);
            duration=millis(row);
            search=LibrarySelection.normalized(name+"\n"+path);
            // No ranking evidence in legacy v1/v2 files. Zero/unknown values never match.
            boolean title=source.nameHash!=null && source.nameHash.equals(hashName(source.ref,name));
            boolean bytes=size>0 && size==source.size;
            boolean time=duration>0 && source.duration>0 && Math.abs(duration-source.duration)<=1000;
            score=(title?4:0)+(bytes?3:0)+(time?2:0);
        }
        boolean suggested() {return score>=3;}
    }

    private final Set<String> used=new HashSet<>();
    final Map<String,Source> missing=new LinkedHashMap<>();
    final Map<String,String> chosen;

    BackupLinks(Map<String,String> choices) {
        chosen=Collections.unmodifiableMap(new HashMap<>(choices));
    }

    private static long millis(JSONObject row) {
        return Math.max(0,Math.round(row.optDouble("duration",0)*1000));
    }

    private static String hashName(String ref,String name) {
        return Backup.digest(ref+"\n"+LibrarySelection.normalized(name));
    }

    static JSONArray hint(String ref,JSONObject row) {
        return new JSONArray().put(ref).put(hashName(ref,row.optString("name")))
                .put(Math.max(-1,row.optLong("size",-1))).put(millis(row));
    }

    JSONObject resolve(String ref,Map<String,JSONObject> rows) {
        used.add(ref);
        JSONObject exact=rows.get(ref);
        if(exact!=null)return exact;
        Source source=missing.computeIfAbsent(ref,key->new Source(key,missing.size()+1));
        JSONObject selected=rows.get(chosen.get(ref));
        if(selected!=null)source.selected=selected.optString("name");
        return selected;
    }

    void validate(JSONArray hints,Map<String,JSONObject> rows) throws JSONException {
        Set<String> targets=new HashSet<>();
        for(Map.Entry<String,String> choice:chosen.entrySet()) {
            // Reject stale selections, many-to-one mappings and collisions with exact matches.
            String target=choice.getValue();
            require(missing.containsKey(choice.getKey()) && rows.containsKey(target)
                    && !used.contains(target) && targets.add(target));
        }
        if(hints==null)return;
        require(hints.length()==used.size());
        Set<String> refs=new HashSet<>();
        for(int i=0;i<hints.length();i++) {
            JSONArray row=hints.getJSONArray(i);
            require(row.length()==4 && row.get(0) instanceof String && row.get(1) instanceof String);
            String ref=row.getString(0),hash=row.getString(1);
            require(used.contains(ref) && refs.add(ref) && Backup.REFERENCE.matcher(hash).matches());
            long size=integer(row.get(2),-1,Long.MAX_VALUE);
            long duration=integer(row.get(3),0,Long.MAX_VALUE);
            Source source=missing.get(ref);
            if(source!=null) {
                source.nameHash=hash;
                source.size=size;
                source.duration=duration;
            }
        }
    }

    List<Candidate> candidates(Source source,JSONArray visible) throws JSONException {
        Set<String> unavailable=new HashSet<>(used);
        unavailable.addAll(chosen.values());
        List<Candidate> candidates=new ArrayList<>();
        for(var entry:new Backup.Catalog(visible).rows.entrySet()) {
            if(!unavailable.contains(entry.getKey()))
                candidates.add(new Candidate(entry.getKey(),entry.getValue(),source));
        }
        candidates.sort(Comparator.comparingInt((Candidate c)->c.score).reversed()
                .thenComparing(c->c.search).thenComparing(c->c.ref));
        return candidates;
    }
}
