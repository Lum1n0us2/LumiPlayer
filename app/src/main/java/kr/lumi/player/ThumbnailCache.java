package kr.lumi.player;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/** Only JPEGs keyed by the current source revision are eligible. All disk work runs off the UI thread. */
final class ThumbnailCache {
    private final File directory;
    private final long memoryLimit,diskLimit;
    private final Map<String,byte[]> memory=new LinkedHashMap<>(64,.75f,true);
    private final Map<String,Long> disk=new LinkedHashMap<>(64,.75f,true);
    private final Object[] loaders={new Object(),new Object()};
    private long memoryBytes,diskBytes;
    private boolean initialized;
    private int epoch;
    private boolean privateMode;
    synchronized void privateMode(boolean enabled) {
        if(privateMode==enabled)return;
        privateMode=enabled;
        epoch++; // Discard any decode already in flight.
    }
    private Set<String> valid=java.util.Collections.emptySet();

    ThumbnailCache(File directory) {this(directory,8L<<20,96L<<20);}
    ThumbnailCache(File directory,long memoryLimit,long diskLimit) {
        this.directory=directory;
        this.memoryLimit=memoryLimit;
        this.diskLimit=diskLimit;
    }

    private void open() {
        if(initialized)return;
        if(!directory.isDirectory() && !directory.mkdirs())return;
        File[] files=directory.listFiles();
        if(files==null)return;
        Arrays.sort(files,Comparator.comparingLong(File::lastModified));
        for(File file:files) {
            if(!file.isFile())continue;
            if(!file.getName().endsWith(".jpg")){file.delete();continue;}
            long length=file.length();
            disk.put(file.getName(),length);
            diskBytes+=length;
        }
        initialized=true;
        trim();
    }

    private void trim() {
        while(diskBytes>diskLimit || disk.size()>4096)removeDisk(disk.keySet().iterator().next());
    }
    private void removeDisk(String name) {
        Long size=disk.remove(name);
        if(size!=null) {
            diskBytes-=size;
            new File(directory,name).delete();
        }
    }
    private void remember(String name,byte[] data) {
        if(data.length>memoryLimit)return;
        memory.put(name,data);
        memoryBytes+=data.length;
        while(memoryBytes>memoryLimit)memoryBytes-=memory.remove(memory.keySet().iterator().next()).length;
    }

    synchronized void retain(Set<String> versions) {
        open();
        valid=versions;
        for(String name:memory.keySet().toArray(new String[0]))
            if(!valid.contains(base(name)))memoryBytes-=memory.remove(name).length;
        for(String name:disk.keySet().toArray(new String[0]))
            if(!valid.contains(base(name)))removeDisk(name);
    }
    private static String base(String name) {
        return name.substring(0,name.indexOf('.'));
    }
    synchronized long bytes() {open();return diskBytes;}
    synchronized void trimMemory() {memory.clear();memoryBytes=0;}
    synchronized void clear() {
        epoch++;
        trimMemory();
        open();
        for(String name:disk.keySet().toArray(new String[0]))removeDisk(name);
    }

    byte[] get(String version,boolean large,Supplier<byte[]> generate) {
        String name=version+(large?".large.jpg":".jpg");
        // Coalesce repeated requests for the same image and limit concurrent full-frame decodes.
        synchronized(loaders[name.hashCode()&1]) {
            int started;
            synchronized(this) {
                if(privateMode || !valid.contains(version))return null;
                started=epoch;
                byte[] hit=memory.get(name);
                if(hit!=null)return hit;
                Long length=disk.get(name);
                if(length!=null) {
                    File file=new File(directory,name);
                    if(length>0 && length<=memoryLimit && file.length()==length) {
                        try {
                            byte[] data=Files.readAllBytes(file.toPath());
                            file.setLastModified(System.currentTimeMillis());
                            remember(name,data);
                            return data;
                        } catch(IOException ignored) {}
                    }
                    removeDisk(name);
                }
            }
            byte[] data=generate.get();
            if(data==null || data.length==0)return null;
            synchronized(this) {
                if(started!=epoch || !valid.contains(version))return null;
                remember(name,data);
                if(data.length<=diskLimit && data.length<=memoryLimit) {
                    File temp=new File(directory,name+".tmp");
                    try {
                        Files.write(temp.toPath(),data);
                        if(temp.renameTo(new File(directory,name))) {
                            disk.put(name,(long)data.length);
                            diskBytes+=data.length;
                            trim();
                        }
                    } catch(IOException ignored) {
                        // A full or reclaimed cache must not block playback.
                    } finally {if(temp.exists())temp.delete();}
                }
                return data;
            }
        }
    }
}
