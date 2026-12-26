package kr.lumi.player;

import android.content.SharedPreferences;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Handler;
import android.provider.MediaStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

/** Serializes scans, retains the last published snapshot and sends only changed video rows. */
final class LibraryController {
    private final MainActivity owner;
    private final VideoLibrary library;
    private final MediaAccess permissions;
    private final SharedPreferences options;
    private final Handler ui;
    private final Executor worker,images;
    private volatile Publication published;
    private volatile int generation;
    private volatile boolean includeRates;
    private boolean watching,dirty,scannedOnResume;
    private String ratePath="";
    private PlaylistDialogs savedLists;
    private final Runnable refreshChanges=this::refresh;
    private final ContentObserver changes;

    LibraryController(MainActivity owner,VideoLibrary library,MediaAccess permissions,SharedPreferences options,
                      Handler ui,Executor worker,Executor images) {
        this.owner=owner;
        this.library=library;
        this.permissions=permissions;
        this.options=options;
        this.ui=ui;
        this.worker=worker;
        this.images=images;
        changes=new ContentObserver(ui) {
            @Override public void onChange(boolean selfChange) {
                dirty=true;
                ui.removeCallbacks(refreshChanges);
                ui.postDelayed(refreshChanges,800);
            }
        };
        images.execute(()->BookmarkCache.trim(owner.getApplicationContext()));
    }

    void initialize(boolean rates) {
        invalidate();
        published=null;
        ratePath="";
        includeRates=rates;
        scannedOnResume=false;
    }
    void invalidate() {generation++;}
    void pause() {scannedOnResume=false;}
    void dismissLists() {
        if(savedLists!=null)savedLists.dismiss();
        savedLists=null;
    }
    void destroy() {
        dismissLists();
        invalidate();
        if(watching)owner.getContentResolver().unregisterContentObserver(changes);
    }
    boolean published() {return published!=null;}
    JSONObject row(String id) {
        Publication snapshot=published;
        return snapshot==null || id==null?null:snapshot.entries.get(id);
    }

    private boolean blocked() {
        return !owner.active() || !owner.ready() || permissions.requesting()
                || owner.files().picking() || owner.files().busy();
    }
    private void refresh() {
        if(!blocked() && !owner.player().showing())scan(null);
    }
    void afterPlayback(boolean external) {
        if(!owner.active() || owner.files().openingExternal())return;
        if(external && published==null)scan(null);
        // A playing video can defer the resume scan. Android can change the set of
        // selected videos without sending a MediaStore content notification.
        else if(dirty || !scannedOnResume)ui.post(refreshChanges);
    }
    void load() {
        if(blocked())return;
        if(owner.files().openingExternal()) {
            owner.files().deliverExternal();
            return;
        }
        if(owner.player().busy() || library.external!=null)return;
        if(permissions.shouldAsk()) {
            permissions.request();
            return;
        }
        if(!scannedOnResume)scan(null,dirty || !watching);
    }

    JSONObject folderOptions() {
        try {return new JSONObject(options.getString("folderOptions","{\"pinned\":[],\"excluded\":[]}"));}
        catch(org.json.JSONException invalid) {return new JSONObject();}
    }

    void setFolderOptions(JSONObject settings) {
        if(settings.optJSONArray("pinned")!=null && settings.optJSONArray("excluded")!=null)
            options.edit().putString("folderOptions",settings.toString()).apply();
    }

    void moveFolderSort(String from,String to) {
        JSONObject folders=folderOptions();
        for(String group:new String[]{"pinned","excluded"}) {
            JSONArray paths=folders.optJSONArray(group);
            if(paths==null)continue;
            for(int i=0;i<paths.length();i++) {
                String path=paths.optString(i);
                if(path.startsWith(from)) {
                    try {paths.put(i,to+path.substring(from.length()));}
                    catch(org.json.JSONException invalid) {throw new IllegalStateException(invalid);}
                }
            }
        }
        setFolderOptions(folders);
        SharedPreferences.Editor edit=options.edit();
        String prefix="folderSort:"+from;
        for(String key:options.getAll().keySet()) {
            if(key.startsWith(prefix))
                edit.putInt("folderSort:"+to+key.substring(prefix.length()),options.getInt(key,0)).remove(key);
        }
        edit.apply();
        owner.js("moveFolderSort("+JSONObject.quote(from)+","+JSONObject.quote(to)+")");
    }

    List<String> queueCandidates() {
        List<String> ids=new ArrayList<>();
        Publication snapshot=published;
        if(snapshot==null)return ids;
        for(int i=0;i<snapshot.rows.length();i++) {
            String id=snapshot.rows.optJSONObject(i).optString("id");
            if(library.listed(id))ids.add(id);
        }
        return ids;
    }

    boolean inLibrary(String id) {
        return library.find(id)!=null;
    }

    String videoTitle(String id) {
        VideoLibrary.Target target=library.target(id);
        return target==null || !library.listed(id)?"사용할 수 없는 영상":target.name;
    }

    void playlists(List<String> ids) {
        if(!owner.active() || owner.player().showing() || owner.files().busy() || owner.files().openingExternal())return;
        if(savedLists!=null)savedLists.dismiss();
        savedLists=new PlaylistDialogs(owner,options,owner.dark());
        savedLists.open(ids);
    }

    JSONArray visibleRows() {
        JSONArray visibleRows=new JSONArray();
        Publication snapshot=published;
        if(snapshot!=null)for(int i=0;i<snapshot.rows.length();i++) {
            JSONObject row=snapshot.rows.optJSONObject(i);
            if(library.listed(row.optString("id")))visibleRows.put(row);
        }
        return visibleRows;
    }

    void requestRates(boolean enabled,String path) {
        String scope=path==null?"":path;
        boolean changed=includeRates!=enabled || !ratePath.equals(scope);
        includeRates=enabled;
        ratePath=scope;
        if(changed && enabled)scan(null,false);
    }
    void scan(Uri picked) {scan(picked,true);}
    private void scan(Uri picked,boolean verify) {
        if(owner.files().busy()){dirty=true;return;}
        if(owner.files().openingExternal())owner.files().deliverExternal();
        scannedOnResume=true;
        dirty=false;
        ui.removeCallbacks(refreshChanges);
        String access=permissions.scope();
        Publication previous=published;
        if(previous!=null && !previous.access.equals(access) && !access.equals("full")
                && !previous.access.equals("denied")) {
            // A full-to-limited grant may remove thousands of titles. Do not
            // show stale banners or search hits while the provider is queried.
            published=null;
            dismissLists();
            if(owner.active())TrialScreens.rowsChanged(owner);
            if(owner.basic()!=null)owner.basic().show(new JSONArray(),access);
            else owner.js("libraryLoaded([],'"+access+"')");
        }
        if(watching && access.equals("denied")) {
            owner.getContentResolver().unregisterContentObserver(changes);
            watching=false;
        }
        if(!watching && !access.equals("denied")) {
            try {
                owner.getContentResolver().registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,true,changes);
                watching=true;
            } catch(SecurityException ignored) {
                // A settings change can revoke permission between the check and registration.
            }
        }
        final int revision=++generation;
        final boolean rates=includeRates;
        final String scope=ratePath;
        final ListFilter filter=new ListFilter(options.getBoolean("nomedia",true),options.getBoolean("showHidden",false));
        worker.execute(()->{
            try {
                if(revision!=generation && picked==null)return;
                JSONArray rows=library.scan(access,picked,filter,verify,
                        ()->generation!=revision || Thread.currentThread().isInterrupted());
                String id=library.getSelectedId();
                if(revision!=generation || owner.isDestroyed())return;
                publishRows(rows,access,revision,picked!=null?id:null);
                if(rates && includeRates && library.hasMissingRates(rows,scope)) {
                    JSONArray enriched=library.withFrameRates(rows,scope,
                            ()->!includeRates || generation!=revision || Thread.currentThread().isInterrupted());
                    if(enriched.length()==rows.length())publishRows(enriched,access,revision,null);
                }
                if(picked!=null && id==null) {
                    Throwable error=library.getSelectedError();
                    ui.post(()->{
                        if(revision==generation && !owner.isDestroyed())
                            owner.player().reportError(error,null,()->scan(picked));
                    });
                }
            } catch(Exception error) {
                ui.post(()->{
                    if(revision!=generation || owner.isDestroyed())return;
                    published=null;
                    if(owner.active())TrialScreens.rowsChanged(owner);
                    if(owner.basic()!=null)owner.basic().show(new JSONArray(),"error");
                    else owner.js("libraryLoaded([],'error')");
                    if(picked!=null)owner.player().reportError(error,null,()->scan(picked));
                });
            }
        });
    }

    // Published rows are immutable. VideoLibrary reuses the same object until a file or its metadata changes.
    private static final class Publication {
        final JSONArray rows;
        final String access;
        final Map<String,JSONObject> entries=new HashMap<>();
        Publication(JSONArray rows,String access) {
            this.rows=rows;
            this.access=access;
            for(int i=0;i<rows.length();i++) {
                JSONObject item=rows.optJSONObject(i);
                entries.put(item.optString("id"),item);
            }
        }
    }

    private String sendRows(JSONArray rows,int revision) {
        // Avoid a multi-megabyte JavaScript expression on large first loads.
        if(rows.length()<=400)return rows.toString();
        for(int i=0;i<rows.length();i+=400) {
            if(revision!=generation || owner.isDestroyed())break;
            JSONArray part=new JSONArray();
            for(int n=i;n<Math.min(rows.length(),i+400);n++)part.put(rows.opt(n));
            String code="libraryPart("+part+","+(i==0)+")";
            ui.post(()->{if(revision==generation && !owner.isDestroyed())owner.js(code);});
        }
        return "takeLibraryParts()";
    }

    private void publishRows(JSONArray rows,String access,int revision,String playId) {
        if(revision!=generation || owner.isDestroyed())return;
        Publication old=published;
        boolean same=old!=null && rows==old.rows && access.equals(old.access);
        Publication next=same?old:new Publication(rows,access);
        JSONArray updates=new JSONArray(),removed=new JSONArray();
        if(!same && old!=null) {
            for(Map.Entry<String,JSONObject> e:next.entries.entrySet())
                if(e.getValue()!=old.entries.get(e.getKey()))updates.put(e.getValue());
            for(String id:old.entries.keySet())if(!next.entries.containsKey(id))removed.put(id);
        }
        boolean changed=old==null || !access.equals(old.access) || updates.length()>0 || removed.length()>0;
        String message;
        if(!changed || owner.basic()!=null)message="";
        else if(old==null)message="libraryLoaded("+sendRows(rows,revision)+",'"+access+"')";
        else message="libraryDelta("+sendRows(updates,revision)+","+removed+",'"+access+"')";
        ui.post(()->{
            if(revision!=generation || owner.isDestroyed())return;
            if(!access.equals(permissions.scope())) {
                scan(null);
                return;
            }
            published=next;
            if(changed && owner.active())TrialScreens.rowsChanged(owner);
            if(owner.basic()!=null) {
                if(changed)owner.basic().show(rows,access);
                if(playId!=null)owner.player().requestBasicVideo(playId);
            } else {
                String code=(options.contains("fileChanges")?"applyFileChanges();":"")+message;
                if(playId!=null)code+=";navigate(1);playVideo(byId("+JSONObject.quote(playId)+"))";
                if(!code.isEmpty())owner.js(code);
            }
            if(playId==null)owner.player().restoreBackground();
        });
    }
    void thumbnailInfo(boolean clear) {
        images.execute(()->{
            if(clear) {
                library.cache.clear();
                BookmarkCache.clear(owner.getApplicationContext());
            }
            long bytes=library.cache.bytes()+BookmarkCache.bytes(owner.getApplicationContext());
            ui.post(()->{
                if(owner.isDestroyed())return;
                if(owner.basic()!=null)owner.basic().cacheInfo(bytes,clear);
                else owner.js("cacheInfo("+bytes+","+clear+")");
            });
        });
    }
}
