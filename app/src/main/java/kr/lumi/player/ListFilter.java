package kr.lumi.player;

import java.io.File;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Per-scan rules shared by the media index, linked folders and previously opened documents. */
final class ListFilter {
    final boolean recognizeNoMedia, showHidden;
    private final Map<File,Boolean> markerCache=new HashMap<>();
    private final Set<String> excludedPaths=new HashSet<>();

    ListFilter(boolean recognizeNoMedia, boolean showHidden) {
        this.recognizeNoMedia=recognizeNoMedia;
        this.showHidden=showHidden;
    }

    // The trailing slash is significant: a marker in Trip/ must not hide Trips/.
    void markDirectory(String path) {
        if(recognizeNoMedia)excludedPaths.add(path);
    }

    boolean include(String path,String name,File directory) {
        if(name.equals(".nomedia") || name.startsWith(".pending-") || name.startsWith(".trashed-"))return false;
        if(!showHidden && (name.startsWith(".") || path.startsWith(".") || path.contains("/.")))return false;
        if(!recognizeNoMedia)return true;
        if(!excludedPaths.isEmpty()) {
            if(excludedPaths.contains(""))return false;
            for(int slash=path.indexOf('/');slash>=0;slash=path.indexOf('/',slash+1)) {
                if(excludedPaths.contains(path.substring(0,slash+1)))return false;
            }
        }
        return !hasMarker(directory);
    }

    private boolean hasMarker(File dir) {
        if(dir==null || dir.getParent()==null)return false;
        Boolean known=markerCache.get(dir);
        if(known!=null)return known;
        boolean found=hasMarker(dir.getParentFile());
        if(!found) {
            try {found=new File(dir,".nomedia").isFile();}
            catch(SecurityException ignored) { /* Scoped storage may only expose the media index. */ }
        }
        markerCache.put(dir,found);
        return found;
    }
}
