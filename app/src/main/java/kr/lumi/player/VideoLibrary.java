package kr.lumi.player;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.UriPermission;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.media.MediaExtractor;
import android.media.MediaFormat;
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
import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Only exposes stable opaque identifiers to the UI, never raw content URIs. */
final class VideoLibrary {
    private final Context context;
    private final ContentResolver resolver;
    private volatile Map<String,Uri> sources = new LinkedHashMap<>();
    private final LruCache<String,byte[]> cache = new LruCache<String,byte[]>(8*1024*1024) {
        @Override protected int sizeOf(String key, byte[] data) { return data.length; }
    };
    private final LruCache<String,Integer> rates = new LruCache<>(4096);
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
            boolean scoped=Build.VERSION.SDK_INT>=29;
            String[] columns = { Media._ID, Media.DISPLAY_NAME, Media.BUCKET_DISPLAY_NAME,
                    Media.SIZE, Media.DURATION, Media.DATE_MODIFIED, Media.WIDTH, Media.HEIGHT,
                    Media.MIME_TYPE, scoped?Media.RELATIVE_PATH:Media.DATA,
                    scoped?Media.VOLUME_NAME:Media.BUCKET_ID };
            // The external collection includes removable storage and respects selected-only access.
            Uri collection = Media.EXTERNAL_CONTENT_URI;
            try (Cursor cursor = resolver.query(collection, columns, null, null, Media.DATE_MODIFIED+" DESC")) {
                while (cursor != null && cursor.moveToNext()) {
                    String volume = scoped ? cursor.getString(10) : null;
                    Uri base = volume==null ? collection : Media.getContentUri(volume);
                    Uri uri = ContentUris.withAppendedId(base, cursor.getLong(0));
                    String id = "m" + cursor.getLong(0) + "_" + cursor.getLong(3);
                    String path = cursor.getString(9);
                    String bucket = cursor.getString(2);
                    if(!scoped && path!=null) {
                        path=new File(path).getParent();
                        if(path!=null)path=path.replaceFirst("^/storage/emulated/[0-9]+/","")
                                .replaceFirst("^/storage/","")+"/";
                    }
                    if(path==null || path.isEmpty())path=bucket==null?"기타/":bucket+"/";
                    if(volume!=null && !MediaStore.VOLUME_EXTERNAL_PRIMARY.equals(volume))
                        path="외장 저장소 ("+volume+")/"+path;
                    JSONObject item=row(id,cursor.getString(1),bucket,cursor.getLong(3),
                            cursor.getLong(4),cursor.getLong(5)*1000L);
                    item.put("path",path).put("width",cursor.getInt(6)).put("height",cursor.getInt(7))
                            .put("mime",cursor.getString(8));
                    next.put(id,uri);
                    rows.put(item);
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

    private static String rateKey(JSONObject v) {
        return v.optString("id")+"_"+v.optLong("modified");
    }

    boolean hasMissingRates(JSONArray rows) throws JSONException {
        boolean missing=false;
        for(int i=0;i<rows.length();i++) {
            JSONObject v=rows.getJSONObject(i);
            Integer fps=rates.get(rateKey(v));
            if(fps==null)missing=true;
            else v.put("fps",fps);
        }
        return missing;
    }

    // Keep the initial list available while track metadata is read on the worker.
    JSONArray withFrameRates(JSONArray items,java.util.function.BooleanSupplier cancelled) throws JSONException {
        JSONArray enriched=new JSONArray();
        for(int i=0;i<items.length() && !cancelled.getAsBoolean();i++) {
            JSONObject v=items.getJSONObject(i);
            if(!v.has("fps")) {
                int fps=readFrameRate(find(v.getString("id")));
                rates.put(rateKey(v),fps);
                // The original objects may still be in use by the native adapter.
                v=new JSONObject(v.toString()).put("fps",fps);
            }
            enriched.put(v);
        }
        return enriched;
    }

    // Read the encoded video track on demand. Capture speed can differ from playback speed.
    private int readFrameRate(Uri uri) {
        MediaExtractor tracks=new MediaExtractor();
        try {
            tracks.setDataSource(context,uri,null);
            for(int i=0;i<tracks.getTrackCount();i++) {
                MediaFormat format=tracks.getTrackFormat(i);
                String type=format.getString(MediaFormat.KEY_MIME);
                if(type!=null && type.startsWith("video/") && format.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                    try {return format.getInteger(MediaFormat.KEY_FRAME_RATE);}
                    catch(ClassCastException e) {return Math.round(format.getFloat(MediaFormat.KEY_FRAME_RATE));}
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // Some providers only support streaming.
        } finally { tracks.release(); }
        return 0;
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
                rows.put(row(id,c.getString(0),"불러온 파일",c.getLong(1),duration,0).put("mime",type));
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
