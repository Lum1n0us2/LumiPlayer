package kr.lumi.player;

import java.io.File;
import java.util.HashMap;
import java.util.Map;

/** Per-scan rules shared by the media index and previously opened documents. */
final class ListFilter {
    final boolean recognizeNoMedia, showHidden;
    private final Map<File,Boolean> markerCache=new HashMap<>();

    ListFilter(boolean recognizeNoMedia, boolean showHidden) {
        this.recognizeNoMedia=recognizeNoMedia;
        this.showHidden=showHidden;
    }

    boolean include(String path,String name,File directory) {
        if(name.equals(".nomedia") || name.startsWith(".pending-") || name.startsWith(".trashed-"))return false;
        if(!showHidden && (name.startsWith(".") || path.startsWith(".") || path.contains("/.")))return false;
        return !recognizeNoMedia || !hasMarker(directory);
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
