package kr.lumi.player;

import android.app.Activity;
import android.graphics.Rect;
import android.view.accessibility.AccessibilityManager;

import androidx.core.content.ContextCompat;
import androidx.core.util.Consumer;
import androidx.window.java.layout.WindowInfoTrackerCallbackAdapter;
import androidx.window.layout.DisplayFeature;
import androidx.window.layout.FoldingFeature;
import androidx.window.layout.WindowInfoTracker;
import androidx.window.layout.WindowLayoutInfo;

/** Track the current window, including hinges which report zero width on a continuous display. */
final class WindowPosture implements Consumer<WindowLayoutInfo>, AccessibilityManager.TouchExplorationStateChangeListener {
    private final Activity activity;
    private final WindowInfoTrackerCallbackAdapter tracker;
    private final AccessibilityManager accessibility;
    private final Runnable changed;
    private Rect fold;

    WindowPosture(Activity owner,Runnable changed) {
        activity=owner;
        this.changed=changed;
        tracker=new WindowInfoTrackerCallbackAdapter(WindowInfoTracker.getOrCreate(owner));
        accessibility=owner.getSystemService(AccessibilityManager.class);
    }

    void start() {
        accessibility.addTouchExplorationStateChangeListener(this);
        tracker.addWindowLayoutInfoListener(activity,ContextCompat.getMainExecutor(activity),this);
        changed.run();
    }

    void stop() {
        tracker.removeWindowLayoutInfoListener(this);
        accessibility.removeTouchExplorationStateChangeListener(this);
    }

    @Override public void accept(WindowLayoutInfo info) {
        fold=null;
        for(DisplayFeature feature:info.getDisplayFeatures()) {
            if(feature instanceof FoldingFeature) {
                fold=feature.getBounds();
                break;
            }
        }
        changed.run();
    }

    @Override public void onTouchExplorationStateChanged(boolean enabled) { changed.run(); }
    boolean exploring() {return accessibility.isTouchExplorationEnabled();}

    // Return the crease relative to the content area, excluding system bars and cutouts.
    Rect crease(int x,int y,int w,int h) {
        if(fold==null || w<=0 || h<=0)return null;
        Rect local=new Rect(fold);
        local.offset(-x,-y);
        if(local.height()>local.width()) {
            if(local.left<=0 || local.right>=w || local.bottom<=0 || local.top>=h)return null;
        } else if(local.top<=0 || local.bottom>=h || local.right<=0 || local.left>=w)return null;
        return local;
    }
}
