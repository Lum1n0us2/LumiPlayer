package kr.lumi.player;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class LibrarySelectionChecks {
    public static void main(String[] args) throws Exception {
        Map<String,String> cache=new HashMap<>();
        Set<String> excluded=Set.of("Movies/여행/비공개/");
        String query=LibrarySelection.normalized("여행");
        List<String> hits=new ArrayList<>();
        for(int i=0;i<123;i++) {
            String path=switch(i) {
                case 120 -> "Movies/여행/비공개/2025/";
                case 121 -> "Other/여행/";
                case 122 -> "Movies/일상/";
                default -> i%2==0?"Movies/여행/비공개 아님/":"Movies/기타/";
            };
            String name=i%2==0?"clip.mp4":"여행.mp4";
            if(!LibrarySelection.inScope(path,"Movies/",excluded)
                    || !LibrarySelection.matches(name,path,query,cache))continue;
            hits.add("v"+i);
        }
        assert hits.size()==120 && hits.contains("v119") && !hits.contains("v120");
        assert LibrarySelection.matches("a.mp4","Movies/Trip/","trip",cache);
        assert LibrarySelection.matches("Trip.mp4","Movies/","trip",cache);
        System.out.println("Search across 120 results, ancestor exclusions and folder scope passed.");
        if(args.length==0 || !args[0].equals("--json"))return;
        List<JSONObject> rows=new ArrayList<>();
        Set<String> selected=new LinkedHashSet<>();
        for(String id:hits) {
            JSONObject row=new JSONObject().put("id",id).put("size",30_000_000L).put("direct",true);
            rows.add(row);
            selected.add(LibrarySelection.key(row));
        }
        selected.add("stale");
        LibrarySelection all=new LibrarySelection(rows,selected,Map.of());
        assert all.keys.size()==120 && all.ids.size()==120 && all.ids.contains("v119");
        assert all.bytes==3_600_000_000L && all.removable() && !all.foldersOnly();
        JSONObject folder=new JSONObject().put("group","Movies/").put("id","v0");
        Map<String,List<JSONObject>> members=Map.of("Movies/",rows);
        LibrarySelection group=new LibrarySelection(List.of(folder),Set.of("Movies/"),members);
        assert group.foldersOnly() && !group.removable() && group.ids.equals(all.ids);
        JSONObject child=rows.get(0);
        LibrarySelection overlap=new LibrarySelection(List.of(folder,child),Set.of("Movies/","v0"),members);
        assert !overlap.foldersOnly() && !overlap.folders.isEmpty() && !overlap.removable();
        assert overlap.ids.equals(all.ids) && overlap.bytes==all.bytes;
        JSONObject indexed=new JSONObject().put("id","m1");
        LibrarySelection mixed=new LibrarySelection(List.of(child,indexed),Set.of("v0","m1"),Map.of());
        assert !mixed.removable() && mixed.unknownSize && mixed.bytes==30_000_000L;
        System.out.println("Filtered selection, ancestor exclusions, folder overlap and direct file checks passed.");
    }
}
