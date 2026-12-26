package kr.lumi.player;

import android.content.SharedPreferences;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

final class PlaylistChecks {
    public static void main(String[] args) {
        assert ExternalVideo.accepts("content","media","video/mp4",null);
        assert ExternalVideo.accepts("content","cloud.example","application/octet-stream","video/webm");
        assert !ExternalVideo.accepts("content","media","audio/mp4","video/mp4");
        assert !ExternalVideo.accepts("content","media","image/jpeg","video/*");
        assert !ExternalVideo.accepts("file","media","video/mp4","video/mp4");
        assert !ExternalVideo.accepts("https","example.org","video/mp4","video/mp4");
        assert !ExternalVideo.accepts("content","","video/mp4","video/mp4");
        assert ExternalVideo.temporary("once_123") && !ExternalVideo.temporary("m12_345");
        System.out.println("External file type and URI scope checks passed.");
        if(args.length==0 || !args[0].equals("--json"))return;
        HistoryChecks disk=new HistoryChecks();
        SharedPreferences prefs=disk.preferences();
        Map<String,String> files=new LinkedHashMap<>();
        for(int i=1;i<=3;i++)files.put("v"+i,"제"+i+"편.mp4");
        String name="여행";
        assert SavedPlaylists.add(prefs,name,true,files)==0;
        assert SavedPlaylists.add(prefs,name,true,files)==-1;
        assert SavedPlaylists.add(prefs,name,false,files)==3;
        SavedPlaylists.Playlist list=SavedPlaylists.read(disk.preferences()).get(0);
        PlaybackQueue queue=new PlaybackQueue(list.playable(files::containsKey),"v1",true);
        queue.started();
        queue.reorder(2,1);
        assert queue.current().equals("v1") && queue.afterEnd().equals("v3");
        queue.remove("v2");
        assert SavedPlaylists.read(prefs).get(0).playable(files::containsKey).equals(List.of("v1","v2","v3"));
        assert list.playable(id->!id.equals("v2")).equals(List.of("v1","v3"));
        assert list.playable(id->false).isEmpty();
        assert SavedPlaylists.add(prefs,name,false,Map.of("v4","새 영상.mp4"))==0;
        assert SavedPlaylists.add(prefs,name,false,Map.of("once_secret","외부.mp4"))==0;
        VideoState.move(prefs,"v1","v1a");
        VideoState.move(prefs,"v1a","v1b");
        VideoState.move(prefs,"v2","");
        BasicLibrary.updateOptions(prefs,false);
        BasicLibrary.updateOptions(prefs,true);
        list=SavedPlaylists.read(disk.preferences()).get(0);
        assert list.titles.size()==4 && !list.titles.containsKey("once_secret");
        assert list.titles.containsValue("제2편.mp4") && !list.titles.containsKey("v2");
        assert list.playable(id->!id.startsWith("missing_")).equals(List.of("v1b","v3","v4"));
        SavedPlaylists.remove(prefs,name,"v4");
        assert SavedPlaylists.read(prefs).get(0).titles.size()==3;
        SavedPlaylists.remove(prefs,name,null);
        assert SavedPlaylists.read(prefs).isEmpty();
        System.out.println("Independent playlist edits, reordering, duplicates, moves and missing items passed.");
    }
}
