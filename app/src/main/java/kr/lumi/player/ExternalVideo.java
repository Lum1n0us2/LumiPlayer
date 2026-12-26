package kr.lumi.player;

import android.content.ContentResolver;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.provider.OpenableColumns;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.Locale;
import java.util.UUID;

/** A single read grant. No persisted permissions, library scans or URI sent to JavaScript. */
final class ExternalVideo {
    final String id="once_"+UUID.randomUUID();
    final VideoLibrary.Target target;
    final long durationUs;

    private ExternalVideo(Uri uri,String name,long durationUs) {
        target=new VideoLibrary.Target(uri,name,"",null,null);
        this.durationUs=durationUs;
    }

    static boolean temporary(String id) {return id!=null && id.startsWith("once_");}

    static boolean accepts(String scheme,String authority,String reported,String requested) {
        if(!"content".equals(scheme) || authority==null || authority.isEmpty())return false;
        // A provider's concrete type takes precedence over the sender's claim.
        String type=reported==null?"":reported.toLowerCase(Locale.ROOT);
        if(type.isEmpty() || type.equals("application/octet-stream"))type=requested;
        return type!=null && type.toLowerCase(Locale.ROOT).startsWith("video/") && type.length()>6;
    }

    static ExternalVideo inspect(ContentResolver resolver,Uri uri,String requested) throws IOException {
        if(uri==null || !ContentResolver.SCHEME_CONTENT.equals(uri.getScheme()) || uri.getAuthority()==null)
            throw new IllegalArgumentException("Not a content URI");
        // Open before probing: expired grants should lead to re-selection even when
        // the provider no longer returns metadata. Do not trust video/* by itself.
        try(AssetFileDescriptor fd=resolver.openAssetFileDescriptor(uri,"r")) {
            if(fd==null)throw new FileNotFoundException();
            if(!accepts(uri.getScheme(),uri.getAuthority(),resolver.getType(uri),requested))
                throw new IllegalArgumentException("Not video");
            MediaExtractor extractor=new MediaExtractor();
            try {
                extractor.setDataSource(fd);
                for(int i=0;i<extractor.getTrackCount();i++) {
                    MediaFormat track=extractor.getTrackFormat(i);
                    String mime=track.getString(MediaFormat.KEY_MIME);
                    if(mime==null || !mime.startsWith("video/"))continue;
                    long length=track.containsKey(MediaFormat.KEY_DURATION)?track.getLong(MediaFormat.KEY_DURATION):0;
                    return new ExternalVideo(uri,displayName(resolver,uri),Math.max(0,length));
                }
            } finally {extractor.release();}
        }
        throw new IllegalArgumentException("Missing video track");
    }

    private static String displayName(ContentResolver resolver,Uri uri) {
        try(Cursor c=resolver.query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)) {
            if(c!=null && c.moveToFirst() && !c.isNull(0)) {
                String name=c.getString(0).trim();
                if(!name.isEmpty())return name;
            }
        } catch(RuntimeException ignored) { /* Optional metadata. */ }
        return "외부 동영상";
    }

    JSONObject row() {
        try {
            return new JSONObject().put("id",id).put("name",target.name).put("duration",durationUs/1_000_000d);
        } catch(JSONException invalid) {throw new IllegalStateException(invalid);}
    }
}
