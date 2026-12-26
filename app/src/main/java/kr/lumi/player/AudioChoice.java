package kr.lumi.player;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.Tracks;

import org.json.JSONArray;
import org.json.JSONException;

/** A numeric track index alone may change on a rescan or with another extractor. */
final class AudioChoice {
    private AudioChoice() {}
    private static String text(String value) {return value==null?"":value;}

    static String serialize(Format format) {
        return new JSONArray().put(text(format.language)).put(text(format.label))
                .put(format.channelCount).put(text(format.id)).toString();
    }

    static TrackSelectionOverride resolve(String saved,Tracks tracks) {
        JSONArray values;
        try {values=new JSONArray(saved);}
        catch(JSONException invalid) {return null;}
        if(values.length()!=4)return null;
        TrackSelectionOverride first=null;
        for(Tracks.Group group:tracks.getGroups()) {
            if(group.getType()!=C.TRACK_TYPE_AUDIO)continue;
            for(int i=0;i<group.length;i++) {
                if(!group.isTrackSupported(i))continue;
                Format f=group.getTrackFormat(i);
                if(!text(f.language).equals(values.optString(0)) || !text(f.label).equals(values.optString(1))
                        || f.channelCount!=values.optInt(2))continue;
                TrackSelectionOverride match=new TrackSelectionOverride(group.getMediaTrackGroup(),i);
                if(text(f.id).equals(values.optString(3)))return match;
                if(first==null)first=match;
            }
        }
        return first;
    }
}
