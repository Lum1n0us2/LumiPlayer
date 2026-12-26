package kr.lumi.player;

import android.app.AlertDialog;
import android.app.Dialog;
import android.content.pm.PackageInfo;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;

import androidx.activity.ComponentDialog;
import androidx.compose.ui.node.RootForTest;
import androidx.compose.ui.semantics.SemanticsActions;
import androidx.compose.ui.semantics.SemanticsNode;
import androidx.compose.ui.semantics.SemanticsProperties;
import androidx.media3.exoplayer.ExoPlayer;

import java.lang.reflect.Proxy;
import java.time.Duration;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowWebView;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.robolectric.util.ReflectionHelpers.getField;
import static org.robolectric.util.ReflectionHelpers.setField;

/** H4. Drive the real Compose semantics tree and the shared Android bookmark editor. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,qualifiers="w412dp-h820dp")
public class TrialTest {
    @Before public void useBundledUi() {
        HostTest.bindPlaybackService();
        PackageInfo info=new PackageInfo();
        info.versionName="130.0.0";
        ShadowWebView.setCurrentWebViewPackage(info);
    }

    private static void frame() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(160));
    }
    private static <T> T find(View view,Class<T> type) {
        if(type.isInstance(view))return type.cast(view);
        if(view instanceof ViewGroup group)for(int i=0;i<group.getChildCount();i++) {
            T found=find(group.getChildAt(i),type);
            if(found!=null)return found;
        }
        return null;
    }
    private static boolean text(View view,String expected) {
        if(view instanceof TextView label && expected.contentEquals(label.getText()))return true;
        if(view instanceof ViewGroup group)for(int i=0;i<group.getChildCount();i++)
            if(text(group.getChildAt(i),expected))return true;
        return false;
    }
    private static boolean click(SemanticsNode node,String title) {
        var config=node.getConfig();
        var label=SemanticsProperties.INSTANCE.getText();
        var click=SemanticsActions.INSTANCE.getOnClick();
        if(config.contains(label) && config.contains(click)
                && config.get(label).stream().anyMatch(t->title.equals(t.toString())))
            return config.get(click).getAction().invoke();
        for(SemanticsNode child:node.getChildren())if(click(child,title))return true;
        return false;
    }
    private static void press(Dialog dialog,String title) {
        frame();
        assertTrue(dialog instanceof ComponentDialog && dialog.isShowing());
        RootForTest root=find(dialog.getWindow().getDecorView(),RootForTest.class);
        assertNotNull("Compose tree not attached",root);
        assertTrue(title,click(root.getSemanticsOwner().getRootSemanticsNode(),title));
        frame();
    }

    @Test public void settingsAndCatalogShareTheOriginalActivity() {
        try(var host=Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity owner=host.get();
            var prefs=Records.open(owner);
            prefs.edit().putBoolean("autoResume",false).apply();
            TrialScreens.open(owner);
            Dialog trial=ShadowDialog.getLatestDialog();
            press(trial,"자동 이어보기");
            assertTrue(prefs.getBoolean("autoResume",false));
            press(trial,"동영상 목록");
            TrialScreens.rowsChanged(owner);
            press(trial,"기존 화면");
            assertFalse(trial.isShowing());
            assertTrue(Records.open(owner).getBoolean("autoResume",false));
            assertNotNull(owner.browser());
        }
    }

    @Test public void composeBookmarkAppearsInOriginalMenuAndOnReopen() {
        try(var host=Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity owner=host.get();
            var prefs=Records.open(owner);
            String id="movie1";
            prefs.edit().putInt("position:"+id,12345).apply();
            PlaybackService service=getField(owner.player(),"playback");
            // Supply a paused decoder timestamp. No media file or protected frame is copied.
            ExoPlayer decoder=(ExoPlayer)Proxy.newProxyInstance(ExoPlayer.class.getClassLoader(),
                    new Class<?>[]{ExoPlayer.class},(proxy,method,args)->switch(method.getName()) {
                        case "getCurrentPosition" -> 12345L;
                        case "getDuration" -> 180000L;
                        case "getPlayWhenReady" -> false;
                        default -> throw new AssertionError(method.getName());
                    });
            setField(service,"player",decoder);
            setField(service,"id",id);
            setField(service,"recordId",id);
            setField(service,"prepared",true);
            setField(owner.player(),"video",new VideoSurface(owner,VideoGeometry.FIT,()->{}));
            PlaybackMenu menu=new PlaybackMenu(owner,service,prefs);
            try {
                menu.show(()->{});
                assertTrue(owner.canCapture());
                TrialScreens.player(menu,service);
                Dialog trial=ShadowDialog.getLatestDialog();
                press(trial,"북마크 추가");
                AlertDialog editor=(AlertDialog)ShadowDialog.getLatestDialog();
                EditText name=find(editor.getWindow().getDecorView(),EditText.class);
                assertNotNull(name);
                name.setText("반복 연습");
                editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
                press(trial,"기존 화면");
                assertTrue(text(menu.content,"반복 연습"));
                assertEquals(12345,PlaybackHistory.position(Records.open(owner),id));
                assertEquals("반복 연습",Bookmarks.read(Records.open(owner),id).entries.get(12345).name);
                assertTrue(text(new PlaybackMenu(owner,service,prefs).content,"반복 연습"));
            } finally {
                TrialScreens.dismiss(owner);
                menu.dismiss();
                setField(owner.player(),"video",null);
                setField(service,"prepared",false);
                setField(service,"player",null);
            }
            host.recreate();
            var reopened=Records.open(host.get());
            assertEquals(12345,PlaybackHistory.position(reopened,id));
            assertEquals("반복 연습",Bookmarks.read(reopened,id).entries.get(12345).name);
        }
    }
}
