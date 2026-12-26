package kr.lumi.player;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.UriPermission;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.provider.MediaStore.Video.Media;
import android.provider.OpenableColumns;
import android.util.LruCache;
import android.util.Size;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Only exposes stable opaque identifiers to the UI, never paths or arbitrary content URIs. */
final class VideoLibrary {
    private final Context context;
    private final ContentResolver resolver;
    private volatile Map<String,Uri> sources = new LinkedHashMap<>();
    private final LruCache<String,byte[]> cache = new LruCache<String,byte[]>(8*1024*1024) {
        @Override protected int sizeOf(String key, byte[] data) { return data.length; }
    };
    private Uri selected;
    private String selectedId;

    VideoLibrary(Context context) {
        this.context = context;
        resolver = context.getContentResolver();
    }

    Uri find(String id) { return sources.get(id); }
    String getSelectedId() { return selectedId; }

    JSONArray scan(boolean canQuery, Uri picked) throws JSONException {
        if (picked != null) selected = picked;
        Map<String,Uri> next = new LinkedHashMap<>();
        JSONArray rows = new JSONArray();
        if (canQuery) {
            String[] columns = { Media._ID, Media.DISPLAY_NAME, Media.BUCKET_DISPLAY_NAME,
                    Media.SIZE, Media.DURATION, Media.DATE_MODIFIED };
            Uri collection = Media.EXTERNAL_CONTENT_URI;
            try (Cursor cursor = resolver.query(collection, columns, null, null, Media.DATE_MODIFIED+" DESC")) {
                while (cursor != null && cursor.moveToNext()) {
                    Uri uri = ContentUris.withAppendedId(collection, cursor.getLong(0));
                    String id = "m" + cursor.getLong(0) + "_" + cursor.getLong(3);
                    next.put(id, uri);
                    rows.put(row(id, cursor.getString(1), cursor.getString(2), cursor.getLong(3),
                            cursor.getLong(4), cursor.getLong(5)*1000L));
                }
            }
        }
        for (UriPermission grant : resolver.getPersistedUriPermissions()) {
            if (grant.isReadPermission() && !grant.getUri().equals(selected))
                addDocument(next, rows, grant.getUri());
        }
        selectedId = selected == null ? null : addDocument(next, rows, selected);
        sources = next;
        return rows;
    }

    private static JSONObject row(String id, String name, String folder, long size, long duration,
                                  long modified) throws JSONException {
        return new JSONObject().put("id",id).put("name",name==null?"동영상":name)
                .put("folder",folder==null||folder.isEmpty()?"기타":folder)
                .put("size",size).put("duration",duration/1000.0).put("modified",modified)
                .put("thumb","thumb/"+id+"?v="+modified);
    }

    private String addDocument(Map<String,Uri> next, JSONArray rows, Uri uri) throws JSONException {
        if (!ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())) return null;
        try {
            String type = resolver.getType(uri);
            if (type==null || !type.startsWith("video/")) return null;
            if (Build.VERSION.SDK_INT>=29) {
                try {
                    Uri mediaUri = MediaStore.getMediaUri(context,uri);
                    if (mediaUri!=null) {
                        String prefix = "m"+ContentUris.parseId(mediaUri)+"_";
                        for (String id:next.keySet()) if (id.startsWith(prefix)) return id;
                    }
                } catch (RuntimeException ignored) { /* Not all providers support this lookup. */ }
            }
            try (Cursor c=resolver.query(uri,new String[]{OpenableColumns.DISPLAY_NAME,
                    OpenableColumns.SIZE},null,null,null)) {
                if (c==null || !c.moveToFirst()) return null;
                String id = "d"+UUID.nameUUIDFromBytes(uri.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                long duration = 0;
                MediaMetadataRetriever metadata = new MediaMetadataRetriever();
                try {
                    metadata.setDataSource(context, uri);
                    duration = Long.parseLong(metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
                } catch (RuntimeException ignored) { /* Updated when playback starts. */ }
                finally { release(metadata); }
                rows.put(row(id,c.getString(0),"불러온 파일",c.getLong(1),duration,0));
                next.put(id,uri);
                return id;
            }
        } catch (RuntimeException unavailable) { return null; }
    }

    // close() is only available from API 29.
    private static void release(MediaMetadataRetriever retriever) {
        try { retriever.release(); } catch (IOException | RuntimeException ignored) {}
    }

    byte[] thumbnail(String id, boolean large) {
        Uri uri=find(id);
        if (uri==null) return null;
        String key=id+(large?"-large":"");
        byte[] hit=cache.get(key);
        if (hit!=null) return hit;
        int width=large?1280:480, height=width*9/16;
        Bitmap bitmap=null;
        try {
            if (Build.VERSION.SDK_INT>=29) {
                try { bitmap=resolver.loadThumbnail(uri,new Size(width,height),null); }
                catch (IOException | RuntimeException ignored) {}
            }
            if (bitmap==null) {
                MediaMetadataRetriever r=new MediaMetadataRetriever();
                try {
                    r.setDataSource(context,uri);
                    if (Build.VERSION.SDK_INT>=27)
                        bitmap=r.getScaledFrameAtTime(-1,MediaMetadataRetriever.OPTION_CLOSEST_SYNC,width,height);
                    else bitmap=r.getFrameAtTime();
                } finally { release(r); }
            }
            if (bitmap==null) return null;
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            bitmap.compress(Bitmap.CompressFormat.JPEG,86,out);
            byte[] bytes=out.toByteArray();
            cache.put(key,bytes);
            return bytes;
        } catch (RuntimeException ignored) { return null; }
        finally { if(bitmap!=null)bitmap.recycle(); }
    }
}
