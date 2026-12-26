package kr.lumi.player;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.os.Looper;
import androidx.media3.exoplayer.ExoPlayer;
import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

/** Run via app_process with the signed APK. Use an isolated preferences store and no personal media. */
public final class PrivacyDevice {
    private static void set(PlaybackService service,String name,Object value) throws Exception {
        Field field=PlaybackService.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(service,value);
    }
    public static void main(String[] args) throws Exception {
        if(Looper.getMainLooper()==null)Looper.prepareMainLooper();
        SharedPreferences prefs=new HistoryChecks().preferences();
        Context context=new ContextWrapper(null) {
            @Override public SharedPreferences getSharedPreferences(String name,int mode) {return prefs;}
        };
        if(PrivacyGate.locked(context))throw new AssertionError("default lock");
        prefs.edit().putBoolean("appLock",true).apply();
        if(!PrivacyGate.locked(context))throw new AssertionError("cold locked");
        PlaybackService service=new PlaybackService();
        Method attach=ContextWrapper.class.getDeclaredMethod("attachBaseContext",Context.class);
        attach.setAccessible(true);
        attach.invoke(service,context);
        set(service,"options",prefs);
        set(service,"prepared",true);
        set(service,"id","a");
        set(service,"privatePlayback",true);
        set(service,"title","private.mp4");
        Method title=PlaybackService.class.getDeclaredMethod("mediaTitle");
        title.setAccessible(true);
        if(!"LumiPlayer".equals(title.invoke(service)))throw new AssertionError("notification title");
        List<String> calls=new ArrayList<>();
        set(service,"player",Proxy.newProxyInstance(ExoPlayer.class.getClassLoader(),new Class<?>[]{ExoPlayer.class},
                (p,m,a)->{
                    calls.add(m.getName());
                    if(m.getName().equals("setVolume") && (Float)a[0]!=0f)throw new AssertionError("volume");
                    return null;
                }));
        PlaybackHistory.save(prefs,"a",180000,false);
        service.play();
        if(!calls.equals(java.util.Arrays.asList("setVolume","pause","release")) || service.id()!=null)
            throw new AssertionError("stale play "+calls);
        if(PlaybackHistory.position(prefs,"a")!=180000)throw new AssertionError("private position");
        System.out.println("F1/F2 cold lock, redacted title, stale play silenced and released, prior 3 min retained");
        long now=System.currentTimeMillis();
        prefs.edit().putLong("seen:a",now-29L*86400000).putLong("seen:b",now-31L*86400000)
                .putInt("position:b",2500).putStringSet("bookmarks:b",java.util.Collections.singleton("1000")).apply();
        if(PlaybackHistory.prune(prefs,30,now)!=1 || prefs.contains("seen:b") || prefs.contains("position:b")
                || !prefs.contains("bookmarks:b") || !prefs.contains("seen:a"))throw new AssertionError("retention");
        JSONArray catalog=new JSONArray().put(new JSONObject().put("id","a").put("name","test.mp4").put("size",225));
        JSONObject web=new JSONObject().put("video-state",new JSONObject().put("a",new JSONObject().put("favorite",true)));
        String text=Backup.export(prefs,catalog,web,Backup.ALL);
        SharedPreferences copy=new HistoryChecks().preferences();
        Backup.Plan first=Backup.preview(copy,catalog,new JSONObject(),text);
        SharedPreferences.Editor editor=copy.edit();
        first.apply(editor);
        editor.commit();
        Backup.Plan second=Backup.preview(copy,catalog,first.web,text);
        if(first.added<2 || second.added!=0 || copy.contains("appLock"))throw new AssertionError("restore");
        try {
            Backup.preview(copy,catalog,first.web,text+"!");
            throw new AssertionError("corrupt");
        } catch(Exception expected) { /* rejected */ }
        System.out.println("F3/F4 Android 29/31 day pruning, bookmark retention, repeated restore and corrupt backup passed");
    }
}
