package kr.lumi.player;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.widget.ImageView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.lang.ref.WeakReference;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** Disposable, app-private JPEGs. Preview tokens are random and never included in backups. */
final class BookmarkCache {
    private static final Executor IO=Executors.newSingleThreadExecutor();
    private static final AtomicInteger generation=new AtomicInteger();
    private static volatile ThumbnailCache store;

    private BookmarkCache() {}

    private static synchronized ThumbnailCache cache(Context context) {
        if(store==null) {
            ThumbnailCache created=new ThumbnailCache(new File(context.getCacheDir(),"bookmarks"),1L<<20,12L<<20);
            created.retain(Bookmarks.previews(context.getSharedPreferences("basicLibrary",0)));
            store=created;
        }
        return store;
    }

    // Called on the host's thumbnail worker.
    static long bytes(Context context) {return cache(context).bytes();}
    static void clear(Context context) {
        generation.incrementAndGet();
        cache(context).clear();
    }
    // Serialize retention snapshots from the host thumbnail and bookmark workers.
    // A trim that began before a save must not discard the new preview afterwards.
    private static synchronized void refresh(ThumbnailCache disk,SharedPreferences prefs) {
        disk.retain(Bookmarks.previews(prefs));
    }
    static void trim(Context context) {
        ThumbnailCache disk=cache(context);
        refresh(disk,context.getSharedPreferences("basicLibrary",0));
        disk.trimMemory();
    }
    static void changed(SharedPreferences prefs) {
        ThumbnailCache disk=store;
        if(disk!=null)IO.execute(()->refresh(disk,prefs));
    }

    static void save(Context context,String token,Bitmap frame) {
        Context app=context.getApplicationContext();
        int epoch=generation.get();
        IO.execute(()->{
            ThumbnailCache disk=cache(app);
            refresh(disk,app.getSharedPreferences("basicLibrary",0));
            disk.get(token,false,()->{
                if(generation.get()!=epoch || frame.isRecycled())return null;
                ByteArrayOutputStream jpeg=new ByteArrayOutputStream();
                try {return frame.compress(Bitmap.CompressFormat.JPEG,85,jpeg)?jpeg.toByteArray():null;}
                catch(RuntimeException | OutOfMemoryError unavailable) {return null;}
            });
        });
    }

    static void load(ImageView target,String token) {
        if(token.isEmpty())return;
        Context app=target.getContext().getApplicationContext();
        int epoch=generation.get();
        WeakReference<ImageView> view=new WeakReference<>(target);
        IO.execute(()->{
            if(view.get()==null || epoch!=generation.get())return;
            byte[] data=cache(app).get(token,false,()->null);
            if(data==null)return;
            Bitmap image;
            try {image=BitmapFactory.decodeByteArray(data,0,data.length);}
            catch(RuntimeException | OutOfMemoryError unavailable) {return;}
            if(image==null)return;
            new Handler(Looper.getMainLooper()).post(()->{
                ImageView item=view.get();
                if(item==null || !item.isAttachedToWindow() || epoch!=generation.get() || PrivacyGate.locked(app))return;
                item.setImageBitmap(image);
                item.setVisibility(ImageView.VISIBLE);
            });
        });
    }
}
