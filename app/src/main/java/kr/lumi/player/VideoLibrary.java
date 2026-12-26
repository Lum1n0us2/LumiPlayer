package kr.lumi.player;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.UriPermission;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.Build;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.MediaStore.Video.Media;
import android.provider.OpenableColumns;
import android.util.Size;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Only exposes stable opaque identifiers to the UI, never raw content URIs. */
final class VideoLibrary {
    private final Context context;
    private final ContentResolver resolver;
    private final SharedPreferences prefs;
    private final Map<String,List<Uri>> grants=new HashMap<>();
    // Store only exact outputs of verified transfers. Never scan the picked tree.
    private static final String OUTPUTS="transferDocuments";
    static final class Target {
        final Uri uri;  // Original identity for MediaStore edits, null for a physical folder.
        final Uri playbackUri;  // A newly chosen document can have a more specific grant.
        final String name,path,identity;
        // Folder targets have an ExternalStorageProvider document ID. Legacy videos
        // have a DATA path. Scoped videos are addressed exclusively by URI.
        final String documentId, legacyFile;
        Target(Uri uri, String name, String path, String documentId, String legacyFile) {
            this(uri,name,path,documentId,legacyFile,uri);
        }
        Target(Uri uri,String name,String path,String documentId,String legacyFile,Uri playbackUri) {
            this(uri,name,path,documentId,legacyFile,playbackUri,null);
        }
        Target(Uri uri,String name,String path,String documentId,String legacyFile,Uri playbackUri,String identity) {
            this.uri=uri;
            this.playbackUri=playbackUri;
            this.name=name;
            this.path=path;
            this.documentId=documentId;
            this.legacyFile=legacyFile;
            this.identity=identity;
        }
    }
    private volatile Map<String,Target> sources = new LinkedHashMap<>();
    final ThumbnailCache cache;
    private final VideoDetails details;
    private volatile Map<String,String> versions=java.util.Collections.emptyMap();
    private volatile Map<String,JSONObject> metadata=new HashMap<>();
    private JSONArray lastRows;
    private String signature;
    private boolean lastHidden,lastMarkers;
    private int mediaRowsRead,metadataReads;
    private Uri selected;
    private String selectedId;
    private RuntimeException selectedError;

    VideoLibrary(Context context,SharedPreferences prefs) {
        this.context=context;
        this.prefs=prefs;
        resolver = context.getContentResolver();
        details=new VideoDetails(context.getCacheDir());
        cache=new ThumbnailCache(new File(context.getCacheDir(),"thumbs-v1"));
    }

    ExternalVideo external;
    Target target(String key) {
        if(external!=null && external.id.equals(key))return external.target;
        return sources.get(key);
    }
    Uri find(String id) {
        Target target=target(id);
        return target==null?null:target.uri;
    }

    private String folderRules;
    private final Set<String> excluded=new HashSet<>();

    // The scan already applies .nomedia and hidden rules. Recheck explicit
    // exclusions here as they can change without rebuilding the media index.
    synchronized boolean listed(String id) {
        Target t=target(id);
        if(t==null || t.uri==null)return false;
        if(ExternalVideo.temporary(id))return true;
        String rules=prefs.getString("folderOptions","{}");
        if(!rules.equals(folderRules)) {
            excluded.clear();
            try {
                JSONArray paths=new JSONObject(rules).optJSONArray("excluded");
                if(paths!=null)for(int i=0;i<paths.length();i++)excluded.add(paths.optString(i));
                folderRules=rules;
            } catch(JSONException invalid) {return false;}
        }
        if(!prefs.getBoolean("showHidden",false) &&
                (t.name.startsWith(".") || t.path.startsWith(".") || t.path.contains("/.")))return false;
        return LibrarySelection.inScope(t.path,"",excluded);
    }

    boolean duplicate(Target current,String name) {
        if(current.uri==null) {
            String parent=current.path.substring(0,current.path.length()-current.name.length()-1);
            Target sibling=target(parent+name+"/");
            return sibling!=null && !sibling.path.equals(current.path);
        }
        for(Target t:sources.values()) {
            if(t.uri!=null && !t.uri.equals(current.uri) && t.path.equals(current.path)
                    && t.name.equalsIgnoreCase(name))return true;
        }
        return false;
    }

    long size(String id) {
        JSONObject row=metadata.get(id);
        return row==null?-1:row.optLong("size",-1);
    }

    boolean sameDocument(Uri expected,Uri picked) {
        if(expected.equals(picked))return true;
        try {
            return expected.getAuthority().equals(picked.getAuthority())
                    && DocumentsContract.isDocumentUri(context,expected)
                    && DocumentsContract.isDocumentUri(context,picked)
                    && DocumentsContract.getDocumentId(expected).equals(DocumentsContract.getDocumentId(picked));
        } catch(RuntimeException unavailable) {return false;}
    }

    private static String documentKey(Uri uri) {
        return "d"+UUID.nameUUIDFromBytes(uri.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private Set<String> outputs() {
        return new HashSet<>(prefs.getStringSet(OUTPUTS,java.util.Collections.emptySet()));
    }
    private static Uri treeRoot(Uri uri) {
        return DocumentsContract.buildTreeDocumentUri(uri.getAuthority(),DocumentsContract.getTreeDocumentId(uri));
    }
    private void release(Uri uri) {
        try { resolver.releasePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION); }
        catch(SecurityException ignored) { /* A temporary grant, or already revoked. */ }
    }

    // Called on the library worker. Individual grants are distinct from MediaStore access.
    boolean forget(String id) {
        List<Uri> uris=grants.get(id);
        if(uris==null || uris.isEmpty())return false;
        for(Uri uri:uris) {
            if(uri.equals(selected))selected=null;
            release(uri);
        }
        for(UriPermission grant:resolver.getPersistedUriPermissions())
            if(grant.isReadPermission() && uris.contains(grant.getUri()))return false;
        signature=null;
        return true;
    }

    boolean rememberOutput(Uri uri) {
        Uri root=treeRoot(uri);
        try {resolver.takePersistableUriPermission(root,Intent.FLAG_GRANT_READ_URI_PERMISSION);}
        catch(SecurityException ignored) { /* Some providers only offer session access. */ }
        Set<String> stored=outputs();
        stored.add(uri.toString());
        // A path-based provider can reuse the URI of a previously removed file.
        String key=documentKey(uri);
        prefs.edit().putStringSet(OUTPUTS,stored).remove("resolved:"+key).apply();
        VideoState.move(prefs,key,"");
        signature=null;
        for(UriPermission grant:resolver.getPersistedUriPermissions())
            if(root.equals(grant.getUri()) && grant.isReadPermission())return true;
        return false;
    }

    void retired(String id,Uri movedTo,boolean permanentlyDeleted) {
        // Metadata migration must not depend on still having a grant to the removed URI.
        try {forget(id);} catch(RuntimeException unavailable) { /* revoked with the old file */ }
        List<Uri> oldGrants=grants.get(id);
        if(oldGrants!=null)for(Uri grant:oldGrants)prefs.edit().remove("resolved:"+documentKey(grant)).apply();
        Set<String> stored=outputs();
        Set<Uri> roots=new HashSet<>();
        SharedPreferences.Editor edit=prefs.edit();
        for(String value:new HashSet<>(stored)) {
            Uri uri=Uri.parse(value);
            String key=documentKey(uri);
            if(uri.equals(movedTo) || !prefs.getString("resolved:"+key,key).equals(id))continue;
            stored.remove(value);
            roots.add(treeRoot(uri));
            edit.remove("resolved:"+key);
        }
        edit.putStringSet(OUTPUTS,stored).apply();
        for(String value:stored)roots.remove(treeRoot(Uri.parse(value)));
        for(Uri root:roots)release(root);
        if(movedTo!=null) {
            String doc=documentKey(movedTo);
            VideoState.move(prefs,id,prefs.getString("resolved:"+doc,doc));
        }
        else if(permanentlyDeleted)VideoState.move(prefs,id,"");
        signature=null;
    }

    void renamed(String id,Uri old,Uri updated) {
        if(old.equals(updated))return;
        if(DocumentsContract.isTreeUri(old)) {
            updated=DocumentsContract.buildDocumentUriUsingTree(old,DocumentsContract.getDocumentId(updated));
            if(old.equals(updated))return;
            rememberOutput(updated);
        } else {
            try { resolver.takePersistableUriPermission(updated,Intent.FLAG_GRANT_READ_URI_PERMISSION); }
            catch(SecurityException ignored) {}
            prefs.edit().remove("resolved:"+documentKey(updated)).apply();
            selected=updated;
        }
        retired(id,updated,false);
    }

    // Register only real ancestors returned by MediaStore. Neither volume roots
    // nor virtual groups such as picked documents are editable directories.
    private static void addFolders(Map<String,Target> targets,String prefix,String volume,String relative) {
        if(volume==null || relative.isEmpty() || relative.startsWith("/"))return;
        StringBuilder path=new StringBuilder();
        for(String segment:relative.split("/")) {
            if(segment.isEmpty() || segment.equals(".") || segment.equals(".."))return;
            if(path.length()>0)path.append('/');
            path.append(segment);
            String key=prefix+path+"/";
            if(!targets.containsKey(key))
                targets.put(key,new Target(null,segment,key,volume+":"+path,null));
        }
    }
    String getSelectedId() { return selectedId; }
    RuntimeException getSelectedError() { return selectedError; }

    private List<Uri> savedDocuments() {
        // Caption grants are not video imports. Reclaim only grants the caption
        // picker owns, after the last link has been removed or settings reset.
        Set<String> captionUris=CaptionLinks.prune(prefs,CaptionLinks.access(resolver));
        List<Uri> documents=new ArrayList<>();
        Set<Uri> retained=new HashSet<>();
        for(String value:outputs()) {
            Uri doc=Uri.parse(value);
            retained.add(treeRoot(doc));
            documents.add(doc);
        }
        for(UriPermission grant:resolver.getPersistedUriPermissions()) {
            if(!grant.isReadPermission())continue;
            Uri uri=grant.getUri();
            if(captionUris.contains(uri.toString()))continue;
            if(!DocumentsContract.isTreeUri(uri)) {
                documents.add(uri);
            } else if(!retained.contains(uri) && StoragePaths.AUTHORITY.equals(uri.getAuthority()) && !grant.isWritePermission()) {
                // Versions through 1.0.0 persisted read-only access to local directories.
                try {resolver.releasePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);}
                catch(SecurityException ignored) { /* Already revoked. */ }
            }
        }
        return documents;
    }

    JSONArray scan(String access,Uri picked,ListFilter filter,boolean verify,BooleanSupplier cancelled) throws JSONException {
        if (picked != null) selected = picked;
        details.load();
        mediaRowsRead=metadataReads=0;
        List<Uri> documents=savedDocuments();
        boolean reusable=selected==null && documents.isEmpty() && lastRows!=null
                && filter.showHidden==lastHidden && filter.recognizeNoMedia==lastMarkers;
        if(reusable && !verify && Build.VERSION.SDK_INT<30 && access.equals(signature))return lastRows;
        Map<String,Target> next = new LinkedHashMap<>();
        Map<String,List<Uri>> nextGrants=new HashMap<>();
        Map<Uri,String> resolved=new LinkedHashMap<>();
        JSONArray rows = new JSONArray();
        boolean matching=selected!=null || !documents.isEmpty();
        Map<String,String> indexed=new HashMap<>();
        if(cancelled.getAsBoolean())return rows;
        MediaIdentity identities=new MediaIdentity(prefs);
        String stamp;
        try(MediaIndex index=new MediaIndex(context,cancelled);
                Cursor cursor=index.query(access,reusable?signature:null,verify,identities.legacy)) {
            stamp=Build.VERSION.SDK_INT<30?access:index.signature();
            mediaRowsRead=index.fetched();
            if(cursor==null && !access.equals("denied")) {
                if(reusable && stamp!=null && stamp.equals(signature))return lastRows;
                throw new IllegalStateException("Unavailable media store");
            }
            boolean scoped=Build.VERSION.SDK_INT>=29;
            Uri collection=Media.EXTERNAL_CONTENT_URI;
            while (cursor != null && cursor.moveToNext()) {
                if(cancelled.getAsBoolean())return rows;
                String volume = scoped ? cursor.getString(10) : null;
                Uri base = volume==null ? collection : Media.getContentUri(volume);
                long rowId=cursor.getLong(0);
                Uri uri = ContentUris.withAppendedId(base,rowId);
                String raw=cursor.getString(9);
                String bucket=cursor.getString(2);
                String relative=scoped?cursor.getString(11):null;
                String storage=MediaStore.VOLUME_EXTERNAL_PRIMARY.equals(volume)?"primary":volume;
                if(!scoped && raw!=null) {
                    String parent=new File(raw).getParent();
                    if(parent!=null && parent.matches("/storage/emulated/[0-9]+(/.*)?")) {
                        storage="primary";
                        relative=parent.replaceFirst("^/storage/emulated/[0-9]+/?","");
                    } else if(parent!=null && parent.matches("/storage/[^/]+(/.*)?")) {
                        storage=parent.split("/")[2];
                        relative=parent.replaceFirst("^/storage/[^/]+/?","");
                    }
                }
                String prefix=StoragePaths.prefix(storage);
                if(relative!=null) {
                    if(relative.equals("/"))relative="";
                    if(!relative.isEmpty() && !relative.endsWith("/"))relative+="/";
                }
                String path=prefix+(relative==null?(bucket==null?"기타":bucket)+"/":relative);
                String name=cursor.isNull(1)?"동영상":cursor.getString(1);
                File parent=raw==null?null:new File(raw).getParentFile();
                if(!filter.include(path,name,parent))continue;
                long bytes=cursor.getLong(3);
                String token=MediaIdentity.token(storage,rowId,index.birth(cursor,volume));
                String id=identities.resolve(rowId,bytes,token,index.previousSource(cursor,volume),next.keySet());
                if(relative!=null)addFolders(next,prefix,storage,relative);
                if(matching) {
                    indexed.put(path+name,id);
                    indexed.put(":"+volume+":"+rowId,id);
                    indexed.merge(":"+rowId,id,(one,two)->"");
                }
                String update=index.indexed()?cursor.getString(15)+":"+cursor.getLong(12)
                        :path+name+":"+cursor.getLong(4)+":"+cursor.getInt(6)+"x"+cursor.getInt(7);
                long modified=cursor.getLong(5)*1000L;
                String revision=revision(id,modified,bytes,volume+":"+update);
                JSONObject item=existing(id,revision);
                if(item==null) {
                    item=row(id,name,bucket,cursor.isNull(3)?-1:cursor.getLong(3),cursor.getLong(4),modified,revision);
                    item.put("path",path).put("width",cursor.getInt(6)).put("height",cursor.getInt(7))
                            .put("mime",cursor.getString(8));
                    details.restore(item,revision);
                }
                next.put(id,new Target(uri,item.getString("name"),path,null,scoped?null:raw,uri,token));
                rows.put(item);
            }
        }
        if(selected!=null && !documents.contains(selected))documents.add(selected);
        selectedError=null;
        for(Uri document:documents) {
            if(cancelled.getAsBoolean())return rows;
            String key=addDocument(next,rows,document,filter,indexed);
            if(key==null)continue;
            resolved.put(document,key);
            if(!DocumentsContract.isTreeUri(document))
                nextGrants.computeIfAbsent(key,k->new ArrayList<>()).add(document);
        }
        selectedId=resolved.get(selected);
        if(selectedId!=null) {
            Target file=next.get(selectedId);
            if(file!=null && !selected.equals(file.uri))
                next.put(selectedId,new Target(file.uri,file.name,file.path,file.documentId,file.legacyFile,selected,file.identity));
        }
        // Do not offer a real folder operation on a mixed virtual group.
        if(next.keySet().stream().anyMatch(id->id.startsWith("d") && !id.endsWith("/")))
            next.remove("불러온 파일/");
        if(cancelled.getAsBoolean())return rows;
        Map<String,String> keys=new HashMap<>();
        Map<String,JSONObject> byId=new HashMap<>();
        for(int i=0;i<rows.length();i++) {
            JSONObject item=rows.getJSONObject(i);
            String id=item.getString("id");
            boolean direct=nextGrants.containsKey(id);
            if(direct!=item.optBoolean("direct")) {
                item=new JSONObject(item.toString()).put("direct",direct);
                rows.put(i,item);
            }
            String url=item.getString("thumb");
            keys.put(id,url.substring(url.indexOf('=')+1));
            byId.put(id,item);
        }
        Set<String> valid=new HashSet<>(keys.values());
        cache.retain(valid);
        details.save(valid);
        versions=keys;
        // A provider can expose a picked document in MediaStore only after indexing.
        // Reconcile only exact URI matches (or the local provider's exact path).
        for(Map.Entry<Uri,String> entry:resolved.entrySet()) {
            String doc=documentKey(entry.getKey()),id=entry.getValue();
            String previous=prefs.getString("resolved:"+doc,doc);
            if(!previous.equals(id)) {
                if(!next.containsKey(previous))VideoState.move(prefs,previous,id);
                prefs.edit().putString("resolved:"+doc,id).apply();
                identities.linked(id);
            }
        }
        identities.finish(prefs,next);
        grants.clear();
        grants.putAll(nextGrants);
        sources=next;
        Records.scanned(prefs,next);
        metadata=byId;
        lastRows=rows;
        lastHidden=filter.showHidden;
        lastMarkers=filter.recognizeNoMedia;
        signature=selected==null && documents.isEmpty()?stamp:null;
        return rows;
    }

    private static String revision(String id,long modified,long bytes,String stamp) {
        String key=id+":"+modified+":"+bytes+":"+stamp;
        return UUID.nameUUIDFromBytes(key.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
    }
    private JSONObject existing(String id,String rev) {
        JSONObject item=metadata.get(id);
        return item!=null && item.optString("thumb").endsWith(rev)?item:null;
    }

    private static boolean needsRate(JSONObject row,String path) {
        return !row.has("fps") && row.optString("path",row.optString("folder")+"/").startsWith(path);
    }
    boolean hasMissingRates(JSONArray rows,String path) throws JSONException {
        for(int i=0;i<rows.length();i++)if(needsRate(rows.getJSONObject(i),path))return true;
        return false;
    }

    // Keep the initial list available while track metadata is read on the worker.
    JSONArray withFrameRates(JSONArray items,String path,BooleanSupplier cancelled) throws JSONException {
        JSONArray enriched=new JSONArray();
        for(int i=0;i<items.length() && !cancelled.getAsBoolean();i++) {
            JSONObject v=items.getJSONObject(i);
            if(needsRate(v,path)) {
                int fps=readFrameRate(find(v.getString("id")));
                // The original objects may still be in use by the native adapter.
                v=new JSONObject(v.toString()).put("fps",fps);
                metadata.put(v.getString("id"),v);
                details.remember(v,version(v.getString("id")));
            }
            enriched.put(v);
        }
        if(enriched.length()==items.length())lastRows=enriched;
        details.save(new HashSet<>(versions.values()));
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
                                  long modified,String revision) throws JSONException {
        return new JSONObject().put("id",id).put("name",name==null?"동영상":name)
                .put("folder",folder==null||folder.isEmpty()?"기타":folder)
                .put("size",size).put("duration",duration/1000.0).put("modified",modified)
                .put("thumb","thumb/"+id+"?v="+revision);
    }

    private void readMetadata(JSONObject item,Uri uri,String key) throws JSONException {
        if(details.restore(item,key))return;
        metadataReads++;
        MediaMetadataRetriever metadata = new MediaMetadataRetriever();
        try {
            metadata.setDataSource(context,uri);
            item.put("duration",Long.parseLong(metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION))/1000.0);
            item.put("width",Integer.parseInt(metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)));
            item.put("height",Integer.parseInt(metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)));
            details.remember(item,key);
        } catch(RuntimeException ignored) { /* Streaming providers may omit metadata. */ }
        finally {release(metadata);}
    }

    private String addDocument(Map<String,Target> next, JSONArray rows,Uri uri,ListFilter filter,Map<String,String> indexed) throws JSONException {
        if (!ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())) return null;
        try {
            String type = resolver.getType(uri);
            if (type==null || !type.startsWith("video/")) return null;
            if (Build.VERSION.SDK_INT>=29) {
                try {
                    Uri mediaUri = MediaStore.getMediaUri(context,uri);
                    if (mediaUri!=null) {
                        String volume=MediaStore.getVolumeName(mediaUri);
                        long row=ContentUris.parseId(mediaUri);
                        String id=indexed.get(":"+volume+":"+row);
                        if(id==null && MediaStore.VOLUME_EXTERNAL.equals(volume))id=indexed.get(":"+row);
                        if(id!=null && !id.isEmpty())return id;
                    }
                } catch (RuntimeException ignored) { /* Not all providers support this lookup. */ }
            }
            try (Cursor c=documentInfo(uri)) {
                if (c==null || !c.moveToFirst()) return null;
                String id=documentKey(uri);
                String name=c.isNull(0)?"동영상":c.getString(0);
                String parent="";
                File directory=null;
                if(StoragePaths.AUTHORITY.equals(uri.getAuthority())) {
                    String doc=DocumentsContract.getDocumentId(uri);
                    String path=StoragePaths.path(doc);
                    parent=path.substring(0,path.lastIndexOf('/')+1);
                    File file=StoragePaths.directory(doc);
                    if(file!=null)directory=file.getParentFile();
                    String duplicate=indexed.get(parent+name);
                    if(duplicate!=null)return duplicate;
                }
                if(!filter.include(parent,name,directory))return null;
                // A file opened both directly and via a destination tree has two grant URIs.
                String identity=uri.getAuthority()+"|"+(DocumentsContract.isDocumentUri(context,uri)?
                        DocumentsContract.getDocumentId(uri):uri.toString());
                if(indexed.containsKey(identity))return indexed.get(identity);
                int column=c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED);
                long modified=column<0?0:c.getLong(column);
                String revision=revision(id,modified,c.getLong(1),parent+name+":"+type);
                JSONObject item=existing(id,revision);
                if(item==null) {
                    String folder="불러온 파일";
                    if(!parent.isEmpty())folder=parent.substring(parent.lastIndexOf('/',parent.length()-2)+1,parent.length()-1);
                    item=row(id,name,folder,c.isNull(1)?-1:c.getLong(1),0,modified,revision).put("mime",type);
                    if(!parent.isEmpty())item.put("path",parent);
                    readMetadata(item,uri,revision);
                }
                rows.put(item);
                next.put(id,new Target(uri,name,parent.isEmpty()?"불러온 파일/":parent,null,null));
                indexed.put(identity,id);
                return id;
            }
        } catch (RuntimeException unavailable) {
            if(uri.equals(selected))selectedError=unavailable;
            return null;
        }
    }

    private Cursor documentInfo(Uri uri) {
        String[] columns={OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE,DocumentsContract.Document.COLUMN_LAST_MODIFIED};
        try {return resolver.query(uri,columns,null,null,null);}
        catch(IllegalArgumentException unavailable) {
            return resolver.query(uri,java.util.Arrays.copyOf(columns,2),null,null,null);
        }
    }

    // close() is only available from API 29.
    private static void release(MediaMetadataRetriever retriever) {
        try { retriever.release(); } catch (IOException | RuntimeException ignored) {}
    }

    String version(String id) {return versions.get(id);}
    byte[] thumbnail(String id,String revision,boolean large) {
        if(revision==null || !revision.equals(version(id)))return null;
        Uri uri=find(id);
        if(uri==null)return null;
        return cache.get(revision,large,()->decode(uri,large));
    }
    private byte[] decode(Uri uri,boolean large) {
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
            return out.toByteArray();
        } catch (RuntimeException | OutOfMemoryError ignored) { return null; }
        finally { if(bitmap!=null)bitmap.recycle(); }
    }
}
