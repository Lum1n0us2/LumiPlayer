package kr.lumi.player;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.provider.MediaStore.Images.Media;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.UUID;

/** Exports are user-confirmed images. The file name never reveals the source title or URI. */
final class SceneGallery {
    static final String FOLDER="Pictures/LumiPlayer";
    private static final String TYPE="image/png";

    static String save(Context context,Bitmap bitmap) throws IOException {
        String stamp=new SimpleDateFormat("yyyyMMdd_HHmmss",Locale.US).format(new Date());
        String name="LumiPlayer_"+stamp+"_"+UUID.randomUUID().toString().substring(0,8)+".png";
        SceneStore.Destination target=Build.VERSION.SDK_INT>=29?
                new Pending(context.getContentResolver(),name):new Legacy(context,name);
        SceneStore.save(target,out->bitmap.compress(Bitmap.CompressFormat.PNG,100,out));
        return FOLDER+"/"+name;
    }

    // Some providers only report a full disk on close. Verify the terminal
    // PNG chunk on the actual file before making the image visible.
    static void checkPng(FileChannel file) throws IOException {
        long size=file.size();
        if(size<45)throw new IOException("Empty image");
        file.position(size-12);
        ByteBuffer end=ByteBuffer.allocate(12);
        while(end.hasRemaining())if(file.read(end)<=0)throw new IOException("Truncated image");
        if(end.getInt(0)!=0 || end.getInt(4)!=0x49454e44 || end.getInt(8)!=0xae426082)
            throw new IOException("Incomplete PNG");
    }

    @androidx.annotation.RequiresApi(29)
    private static final class Pending implements SceneStore.Destination {
        private final ContentResolver resolver;
        private final String name;
        private Uri uri;

        Pending(ContentResolver resolver,String name) {this.resolver=resolver;this.name=name;}
        public OutputStream open() throws IOException {
            ContentValues values=new ContentValues();
            values.put(Media.DISPLAY_NAME,name);
            values.put(Media.MIME_TYPE,TYPE);
            values.put(Media.RELATIVE_PATH,FOLDER);
            values.put(Media.IS_PENDING,1);
            uri=resolver.insert(Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),values);
            if(uri==null)throw new IOException("Cannot create image");
            ParcelFileDescriptor fd=resolver.openFileDescriptor(uri,"w");
            if(fd==null)throw new IOException("Cannot write image");
            return new ParcelFileDescriptor.AutoCloseOutputStream(fd);
        }
        public void publish() throws IOException {
            ParcelFileDescriptor fd=resolver.openFileDescriptor(uri,"r");
            if(fd==null)throw new IOException("Cannot read image");
            try(FileInputStream input=new ParcelFileDescriptor.AutoCloseInputStream(fd)) {
                checkPng(input.getChannel());
            }
            ContentValues values=new ContentValues();
            values.put(Media.IS_PENDING,0);
            if(resolver.update(uri,values,null,null)!=1)throw new IOException("Cannot publish");
        }
        public void discard() {
            if(uri!=null)resolver.delete(uri,null,null);
        }
    }

    private static final class Legacy implements SceneStore.Destination {
        private final Context context;
        private final File destination;
        private File pending;
        @SuppressWarnings("deprecation")
        Legacy(Context context,String name) {
            this.context=context;
            File pictures=Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES);
            destination=new File(new File(pictures,"LumiPlayer"),name);
        }
        public OutputStream open() throws IOException {
            File folder=destination.getParentFile();
            if(!folder.isDirectory() && !folder.mkdirs())throw new IOException("Cannot create album");
            pending=File.createTempFile(".lumi-",".tmp",folder);
            return new FileOutputStream(pending);
        }
        public void publish() throws IOException {
            try(FileInputStream input=new FileInputStream(pending)) {
                checkPng(input.getChannel());
            }
            Files.move(pending.toPath(),destination.toPath());
            try {
                MediaScannerConnection.scanFile(context,new String[]{destination.getAbsolutePath()},new String[]{TYPE},null);
            } catch(RuntimeException ignored) { /* The completed PNG is already in Pictures. */ }
        }
        public void discard() {if(pending!=null)pending.delete();}
    }
}
