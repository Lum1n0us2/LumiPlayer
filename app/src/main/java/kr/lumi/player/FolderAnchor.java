package kr.lumi.player;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** The first visible row, its pixel offset, and the old ordering for deleted rows. */
final class FolderAnchor {
    private final String[] keys;
    private final int first;
    final int top;

    <T> FolderAnchor(List<T> rows,Function<T,String> key,int first,int top) {
        this.first=first;
        this.top=top;
        keys=new String[rows.size()];
        for(int i=0;i<keys.length;i++)keys[i]=key.apply(rows.get(i));
    }

    <T> int locate(List<T> rows,Function<T,String> key) {
        if(rows.isEmpty())return -1;
        if(first<rows.size() && keys[first].equals(key.apply(rows.get(first))))return first;
        Map<String,Integer> positions=new HashMap<>();
        for(int i=0;i<rows.size();i++)positions.put(key.apply(rows.get(i)),i);
        // Prefer the following row on a tie, so previously visible rows stay in view.
        for(int d=0;first+d<keys.length || d<=first;d++) {
            Integer index=first+d<keys.length?positions.get(keys[first+d]):null;
            if(index==null && d>0 && d<=first)index=positions.get(keys[first-d]);
            if(index!=null)return index;
        }
        return Math.min(first,rows.size()-1);
    }
}
