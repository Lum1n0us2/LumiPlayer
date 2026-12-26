package kr.lumi.player;

import android.os.Environment;

import java.io.File;
import java.util.Locale;

/** Maps local document IDs and MediaStore volumes to the same display paths. */
final class StoragePaths {
    static final String AUTHORITY="com.android.externalstorage.documents";

    private StoragePaths() {}

    static String prefix(String volume) {
        return volume==null || volume.equalsIgnoreCase("primary")?"":"외장 저장소 ("+volume.toLowerCase(Locale.ROOT)+")/";
    }
    static String path(String id) {
        int i=id.indexOf(':');
        return i<1?"":prefix(id.substring(0,i))+id.substring(i+1);
    }

    static File directory(String id) {
        int i=id.indexOf(':');
        if(i<1)return null;
        String volume=id.substring(0,i);
        File root=volume.equalsIgnoreCase("primary")?Environment.getExternalStorageDirectory():new File("/storage",volume);
        return new File(root,id.substring(i+1));
    }
}
