package kr.lumi.player;

import android.Manifest;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.res.Configuration;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowWebView;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class HostTest {
    // Robolectric's default connection has a null IBinder. Exercise the same
    // service and listener path as the installed app across host recreation.
    static PlaybackService bindPlaybackService() {
        var app=RuntimeEnvironment.getApplication();
        PlaybackService service=Robolectric.setupService(PlaybackService.class);
        Intent intent=new Intent(app,PlaybackService.class);
        shadowOf(app).setComponentNameAndServiceForBindServiceForIntent(
                intent,new ComponentName(app,PlaybackService.class),service.onBind(intent));
        return service;
    }

    private static void provider(int major) {
        PackageInfo info=new PackageInfo();
        info.versionName=major+".0.0";
        ShadowWebView.setCurrentWebViewPackage(info);
    }

    @Test @Config(sdk=26)
    public void denyingLegacyGalleryWriteKeepsLibraryReadAccess() {
        try(var host=Robolectric.buildActivity(android.app.Activity.class).setup()) {
            var owner=host.get();
            String write=Manifest.permission.WRITE_EXTERNAL_STORAGE;
            shadowOf(owner.getApplication()).grantPermissions(Manifest.permission.READ_EXTERNAL_STORAGE);
            shadowOf(owner.getApplication()).denyPermissions(write);
            MediaAccess grants=new MediaAccess(owner);
            assertFalse(grants.canPublish());
            grants.requestPublish();
            var request=shadowOf(owner).getLastRequestedPermission();
            assertArrayEquals(new String[]{write},request.requestedPermissions);
            assertTrue(grants.publishResult(request.requestCode));
            assertFalse(grants.readResult(request.requestCode));
            assertFalse(grants.canPublish());
            assertFalse(grants.shouldAsk());
            assertEquals("full",grants.scope());
        }
    }

    @Test public void basicLibraryRequestsReadOnlyAndRechecksReducedAccess() {
        provider(104);
        bindPlaybackService();
        String video=Manifest.permission.READ_MEDIA_VIDEO;
        String selected=Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED;
        try(var host=Robolectric.buildActivity(MainActivity.class)) {
            shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(video,selected);
            host.setup();
            MainActivity owner=host.get();
            assertTrue(owner.active());
            assertNotNull(owner.basic());
            assertNull(owner.browser());
            var prompt=shadowOf(owner).getLastRequestedPermission();
            assertNotNull(prompt);
            assertArrayEquals(new String[]{video,selected},prompt.requestedPermissions);
            MediaAccess grants=new MediaAccess(owner);
            assertEquals("denied",grants.scope());
            assertFalse("No automatic second prompt after denial",grants.shouldAsk());
            shadowOf(owner.getApplication()).grantPermissions(video,selected);
            assertEquals("full",grants.scope());
            shadowOf(owner.getApplication()).denyPermissions(video);
            assertEquals("limited",grants.scope());
            shadowOf(owner.getApplication()).denyPermissions(selected);
            assertEquals("denied",grants.scope());
            assertEquals(0,owner.trialRows().length());
        }
    }

    private static JSONObject history(MainActivity owner,String id) throws Exception {
        Object bridge=shadowOf(owner.browser()).getJavascriptInterface("Lumi");
        var read=bridge.getClass().getMethod("readHistory");
        read.setAccessible(true);
        return new JSONObject((String)read.invoke(bridge)).getJSONObject(id);
    }

    @Test public void rotationAndRecreationReadAuthoritativePlaybackState() throws Exception {
        provider(130);
        bindPlaybackService();
        String id="m42_91024";
        try(var host=Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity owner=host.get();
            assertNotNull(owner.browser());
            SharedPreferences records=Records.open(owner);
            assertTrue(PlaybackHistory.save(records,id,31250,false));
            Configuration landscape=new Configuration(owner.getResources().getConfiguration());
            landscape.orientation=Configuration.ORIENTATION_LANDSCAPE;
            host.configurationChange(landscape);
            JSONObject current=history(host.get(),id);
            assertEquals(31.25,current.getDouble("position"),0);
            assertEquals(PlaybackHistory.IN_PROGRESS,current.getInt("status"));
            host.recreate();
            assertNotSame(owner,host.get());
            assertEquals(31.25,history(host.get(),id).getDouble("position"),0);
            assertTrue(PlaybackHistory.save(records,id,0,true));
            JSONObject complete=history(host.get(),id);
            assertEquals(PlaybackHistory.COMPLETE,complete.getInt("status"));
            assertEquals(0,complete.getDouble("position"),0);
        }
    }
}
