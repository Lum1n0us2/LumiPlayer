package kr.lumi.player;

import android.content.ContentResolver;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.net.Uri;

import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Only caption grants acquired here may be returned. A shared document can have multiple readers. */
final class CaptionLinks {
    private static final String OWNED="ownedCaptionGrants";
    private static final String URI="caption:uri:", NAME="caption:name:", CHOICE="caption:choice:";
    private static final int READ=Intent.FLAG_GRANT_READ_URI_PERMISSION;
    private static final int REQUIRED=READ|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION;
    private final SharedPreferences prefs;
    private final String id;

    interface Access {
        boolean held(String value);
        void take(String value);
        void release(String value);
    }

    static Access access(ContentResolver resolver) {
        return new Access() {
            public boolean held(String value) {
                for(UriPermission grant:resolver.getPersistedUriPermissions())
                    if(grant.isReadPermission() && grant.getUri().toString().equals(value))return true;
                return false;
            }
            public void take(String value) {resolver.takePersistableUriPermission(Uri.parse(value),READ);}
            public void release(String value) {resolver.releasePersistableUriPermission(Uri.parse(value),READ);}
        };
    }

    CaptionLinks(SharedPreferences prefs,String id) {this.prefs=prefs;this.id=id;}
    boolean persistent() {return !ExternalVideo.temporary(id);}
    String uri() {return prefs.getString(URI+id,null);}
    String name() {return prefs.getString(NAME+id,"외부 자막");}
    String choice() {return prefs.getString(CHOICE+id,CaptionPolicy.AUTO);}

    void select(String value) {
        if(!persistent())return;
        if(CaptionPolicy.AUTO.equals(value))prefs.edit().remove(CHOICE+id).apply();
        else prefs.edit().putString(CHOICE+id,value).apply();
    }

    boolean remember(Access access,String uri,String name,boolean requested,int flags) {
        if(!requested || !persistent() || (flags & REQUIRED)!=REQUIRED)return false;
        synchronized(VideoState.class) {
            Set<String> owned=owned(prefs);
            try {
                if(!access.held(uri)) {
                    access.take(uri);
                    if(!access.held(uri))return false;
                    owned.add(uri);
                }
            } catch(RuntimeException denied) {return false;}
            prefs.edit().putString(URI+id,uri).putString(NAME+id,name)
                    .putString(CHOICE+id,CaptionPolicy.LINKED).putStringSet(OWNED,owned).apply();
            prune(prefs,access);
            return true;
        }
    }

    void unlink(Access access) {
        synchronized(VideoState.class) {
            SharedPreferences.Editor edit=prefs.edit().remove(URI+id).remove(NAME+id);
            if(CaptionPolicy.LINKED.equals(choice()))edit.remove(CHOICE+id);
            edit.apply();
            prune(prefs,access);
        }
    }

    private static Set<String> owned(SharedPreferences prefs) {
        return new HashSet<>(prefs.getStringSet(OWNED,Collections.emptySet()));
    }

    static Set<String> prune(SharedPreferences prefs,Access access) {
        synchronized(VideoState.class) {
            Set<String> owned=owned(prefs);
            if(owned.isEmpty())return Collections.emptySet();
            Set<String> active=new HashSet<>();
            for(Map.Entry<String,?> entry:prefs.getAll().entrySet())
                if(entry.getKey().startsWith(URI) && entry.getValue() instanceof String value)active.add(value);
            boolean changed=false;
            for(String uri:new HashSet<>(owned)) {
                if(active.contains(uri))continue;
                try {
                    if(access.held(uri))access.release(uri);
                    owned.remove(uri);
                    changed=true;
                } catch(RuntimeException unavailable) { /* Retry on a later scan. */ }
            }
            if(changed)prefs.edit().putStringSet(OWNED,owned).apply();
            return owned;
        }
    }
}
