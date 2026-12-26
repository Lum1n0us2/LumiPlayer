package kr.lumi.player;

import android.util.AtomicFile;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** Optional metadata that requires opening the video. Only accessed on the library worker. */
final class VideoDetails {
    private final AtomicFile file;
    private final Map<String,Details> entries=new HashMap<>();
    private boolean loaded,dirty;

    private static final class Details {
        final int width,height,fps;
        final double duration;
        Details(int width,int height,double duration,int fps) {
            this.width=width;
            this.height=height;
            this.duration=duration;
            this.fps=fps;
        }
    }

    VideoDetails(File directory) {
        file=new AtomicFile(new File(directory,"video-details-v1"));
    }

    void load() {
        if(loaded)return;
        loaded=true;
        if(!file.getBaseFile().exists())return;
        try(DataInputStream in=new DataInputStream(new BufferedInputStream(file.openRead()))) {
            int count=in.readInt();
            for(int i=0;i<count;i++)entries.put(in.readUTF(),
                    new Details(in.readInt(),in.readInt(),in.readDouble(),in.readInt()));
        } catch(IOException e) {
            entries.clear();
            file.delete();
        }
    }

    boolean restore(JSONObject row,String key) throws JSONException {
        Details hit=entries.get(key);
        if(hit==null)return false;
        if(hit.fps>=0)row.put("fps",hit.fps);
        if(hit.width<=0 || hit.height<=0 || !Double.isFinite(hit.duration) || hit.duration<=0)return false;
        row.put("width",hit.width).put("height",hit.height).put("duration",hit.duration);
        return true;
    }

    void remember(JSONObject row,String key) {
        if(row.optLong("modified")<=0)return;
        entries.put(key,new Details(row.optInt("width"),row.optInt("height"),
                row.optDouble("duration",0),row.optInt("fps",-1)));
        dirty=true;
    }

    void save(Set<String> valid) {
        if(entries.keySet().retainAll(valid))dirty=true;
        if(!dirty)return;
        FileOutputStream stream=null;
        try {
            stream=file.startWrite();
            DataOutputStream out=new DataOutputStream(new BufferedOutputStream(stream));
            out.writeInt(entries.size());
            for(Map.Entry<String,Details> entry:entries.entrySet()) {
                Details d=entry.getValue();
                out.writeUTF(entry.getKey());
                out.writeInt(d.width);
                out.writeInt(d.height);
                out.writeDouble(d.duration);
                out.writeInt(d.fps);
            }
            out.flush();
            file.finishWrite(stream);
            dirty=false;
        } catch(IOException e) {
            if(stream!=null)file.failWrite(stream);
        }
    }
}
