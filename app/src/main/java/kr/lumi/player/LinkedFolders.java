package kr.lumi.player;

import android.content.ContentResolver;
import android.content.Intent;
import android.content.UriPermission;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.webkit.MimeTypeMap;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** Optional read-only access to local directories that MediaStore does not index. */
final class LinkedFolders {
    static final String AUTHORITY="com.android.externalstorage.documents";
    private static final String[] FIELDS={Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,Document.COLUMN_SIZE,Document.COLUMN_LAST_MODIFIED};
    private final ContentResolver resolver;

    LinkedFolders(ContentResolver resolver) {this.resolver=resolver;}

    private static boolean localTree(Uri uri) {
        return AUTHORITY.equals(uri.getAuthority()) && DocumentsContract.isTreeUri(uri);
    }

    boolean link(Uri uri) {
        if(!localTree(uri))return false;
        String root=DocumentsContract.getTreeDocumentId(uri);
        int colon=root.indexOf(':');
        if(colon<1 || colon==root.length()-1)return false;
        try {
            resolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);
            return true;
        } catch(SecurityException e) {return false;}
    }

    private List<Uri> trees() {
        List<Uri> grants=new ArrayList<>();
        for(UriPermission permission:resolver.getPersistedUriPermissions())
            if(permission.isReadPermission() && localTree(permission.getUri()))grants.add(permission.getUri());
        return grants;
    }

    private static String key(Uri uri) {
        return UUID.nameUUIDFromBytes(uri.toString().getBytes(StandardCharsets.UTF_8)).toString();
    }

    JSONArray links() {
        JSONArray list=new JSONArray();
        for(Uri tree:trees()) {
            String id=DocumentsContract.getTreeDocumentId(tree);
            try {list.put(new JSONObject().put("key",key(tree)).put("path",path(id)));}
            catch(JSONException e) {throw new IllegalStateException(e);}
        }
        return list;
    }

    void unlink(String key) {
        for(Uri tree:trees()) {
            if(!key(tree).equals(key))continue;
            try {resolver.releasePersistableUriPermission(tree,Intent.FLAG_GRANT_READ_URI_PERMISSION);}
            catch(SecurityException ignored) { /* Already revoked by Android. */ }
        }
    }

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

    static final class Video {
        final String parent,name,type;
        final long bytes,modified;
        final Uri uri;
        Video(Uri tree,String folder,Cursor c,String mime) {
            parent=folder;
            uri=DocumentsContract.buildDocumentUriUsingTree(tree,c.getString(0));
            name=c.getString(1);
            type=mime;
            bytes=c.getLong(3);
            modified=c.getLong(4);
        }
    }

    // Enumerate only granted local trees. A directory may be reachable by two grants.
    // Check the entire directory for a marker before queuing children, in any cursor order.
    List<Video> scan(ListFilter filter,BooleanSupplier cancelled) {
        List<Video> videos=new ArrayList<>();
        Set<String> visited=new HashSet<>();
        for(Uri tree:trees()) {
            ArrayDeque<String> queue=new ArrayDeque<>();
            queue.add(DocumentsContract.getTreeDocumentId(tree));
            while(!queue.isEmpty()) {
                if(cancelled.getAsBoolean())return videos;
                String parent=queue.remove();
                String path=path(parent)+"/";
                if(!visited.add(parent) || !filter.include(path,"",directory(parent)))continue;
                Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,parent);
                try(Cursor cursor=resolver.query(children,FIELDS,null,null,null)) {
                    if(cursor==null)continue;
                    List<String> folders=new ArrayList<>();
                    List<Video> files=new ArrayList<>();
                    boolean exclude=false;
                    while(cursor.moveToNext()) {
                        if(cancelled.getAsBoolean())return videos;
                        String id=cursor.getString(0), name=cursor.getString(1), type=cursor.getString(2);
                        if(name==null || !id.equals(parent+"/"+name))continue;
                        if(Document.MIME_TYPE_DIR.equals(type)) {
                            if(filter.showHidden || !name.startsWith("."))folders.add(id);
                        } else if(filter.recognizeNoMedia && ".nomedia".equals(name)) {
                            filter.markDirectory(path);
                            exclude=true;
                            break;
                        } else if(filter.include(path,name,null)) {
                            if(type==null || type.equals("application/octet-stream")) {
                                String ext=name.substring(name.lastIndexOf('.')+1).toLowerCase(Locale.ROOT);
                                type=MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
                            }
                            if(type!=null && type.startsWith("video/"))files.add(new Video(tree,parent,cursor,type));
                        }
                    }
                    if(!exclude) {
                        queue.addAll(folders);
                        videos.addAll(files);
                    }
                } catch(RuntimeException unavailable) {
                    // A missing removable drive or revoked folder must not break the main library.
                }
            }
        }
        return videos;
    }
}
