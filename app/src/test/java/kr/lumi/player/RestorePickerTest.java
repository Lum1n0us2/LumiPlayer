package kr.lumi.player;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ListView;
import android.widget.SearchView;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={26,35},qualifiers="w360dp-h720dp")
public class RestorePickerTest {
    private static <T extends View> T child(View view,Class<T> type) {
        if(type.isInstance(view))return type.cast(view);
        if(view instanceof ViewGroup parent)for(int i=0;i<parent.getChildCount();i++) {
            T found=child(parent.getChildAt(i),type);
            if(found!=null)return found;
        }
        return null;
    }

    private static AlertDialog current() {
        shadowOf(Looper.getMainLooper()).idle();
        AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(dialog.isShowing());
        assertNotEquals(0,dialog.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE);
        return dialog;
    }

    @Test public void searchAndConfirmAnUnrankedVideoWithoutAutoSelecting() throws Exception {
        try(var controller=Robolectric.buildActivity(Activity.class).setup()) {
            RestorePicker picker=new RestorePicker(controller.get());
            BackupLinks.Source source=new BackupLinks.Source("old",1);
            source.nameHash="unknown";
            source.playlist="여행 · 1번째";
            source.duration=12000;
            source.size=40000;
            var selected=new AtomicReference<String>();
            JSONArray files=new JSONArray();
            for(int i=0;i<100;i++)files.put(new JSONObject().put("id","new"+i).put("name","동영상"+i+".mp4")
                    .put("path","여행/"+i+"/").put("size",40000+i).put("duration",12));
            var choices=new BackupLinks(java.util.Collections.emptyMap()).candidates(source,files);
            assertTrue(choices.get(0).suggested());
            picker.sources(List.of(source),item->picker.candidates(item,choices,selected::set,()->fail()),()->fail());
            ListView sources=current().getListView();
            sources.performItemClick(sources.getChildAt(0),0,0);
            View root=current().getWindow().getDecorView();
            ListView list=child(root,ListView.class);
            assertNotNull(list);
            assertEquals(100,list.getCount());
            assertTrue("A candidate row should be visible",list.getHeight()>0);
            SearchView search=child(root,SearchView.class);
            search.setQuery("여행/71/",false);
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(1,list.getCount());
            assertNull(selected.get());
            list.performItemClick(list.getChildAt(0),0,0);
            assertNull(selected.get());
            current().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(new Backup.Catalog(files).refs.get("new71"),selected.get());
            source.selected="동영상71.mp4";
            picker.candidates(source,choices,selected::set,()->fail());
            current().getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertNull(selected.get());
            picker.dismiss();
        }
    }
}
