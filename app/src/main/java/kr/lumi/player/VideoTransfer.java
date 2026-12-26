package kr.lumi.player;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;

/** One user-selected destination. All provider calls and stream I/O run on a worker. */
final class VideoTransfer {
    private final ContentResolver resolver;
    private final Uri parent,children;

    VideoTransfer(ContentResolver resolver,Uri tree) {
        this.resolver=resolver;
        if(!ContentResolver.SCHEME_CONTENT.equals(tree.getScheme()) || !DocumentsContract.isTreeUri(tree))
            throw new IllegalArgumentException("Expected a document tree");
        String id=tree.getPathSegments().size()==2?DocumentsContract.getTreeDocumentId(tree):
                DocumentsContract.getDocumentId(tree);
        parent=DocumentsContract.buildDocumentUriUsingTree(tree,id);
        children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,id);
    }

    static final class Result {
        final Uri uri;
        final String name;
        final long size;
        final byte[] digest;
        private final Uri source;
        private final VerifiedCopy verified;

        private Result(Uri source,Uri uri,String name,VerifiedCopy verified) {
            this.source=source;
            this.uri=uri;
            this.name=name;
            this.verified=verified;
            size=verified.size;
            digest=verified.digest.clone();
        }
    }

    private VerifiedCopy.Directory snapshot(BooleanSupplier cancelled) throws IOException {
        VerifiedCopy.Directory directory=new VerifiedCopy.Directory();
        String[] columns={Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME};
        try(Cursor c=resolver.query(children,columns,null,null,null)) {
            if(c==null || c.getExtras().getBoolean(DocumentsContract.EXTRA_LOADING)
                    || c.getExtras().getString(DocumentsContract.EXTRA_ERROR)!=null)
                throw new IOException("Directory listing unavailable");
            while(c.moveToNext()) {
                VerifiedCopy.check(cancelled);
                if(c.isNull(0) || c.isNull(1))throw new IOException("Incomplete directory listing");
                directory.add(c.getString(0),c.getString(1));
            }
        }
        return directory;
    }

    Uri createFolder(String name,BooleanSupplier cancelled) throws IOException {
        VerifiedCopy.Directory before=snapshot(cancelled);
        if(before.choose(name,false)==null)throw new IOException("Folder already exists");
        VerifiedCopy.check(cancelled);
        Uri child=DocumentsContract.createDocument(resolver,parent,Document.MIME_TYPE_DIR,name);
        if(child==null || !parent.getAuthority().equals(child.getAuthority())
                || !DocumentsContract.isTreeUri(child)
                || !DocumentsContract.getTreeDocumentId(parent).equals(DocumentsContract.getTreeDocumentId(child))
                || parent.equals(child) || !before.fresh(DocumentsContract.getDocumentId(child),name)
                || !Document.MIME_TYPE_DIR.equals(resolver.getType(child)))
            throw new IOException("Cannot create destination folder");
        return child;
    }

    private long sourceSize(Uri source) throws IOException {
        try(Cursor c=resolver.query(source,new String[]{OpenableColumns.SIZE},null,null,null)) {
            if(c==null || !c.moveToFirst())throw new IOException("Source missing");
            return c.isNull(0)?-1:c.getLong(0);
        }
    }

    private String videoType(Uri source,String name) {
        int dot=name.lastIndexOf('.');
        String type=dot<0?null:MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(name.substring(dot+1).toLowerCase(Locale.ROOT));
        if(type==null || !type.startsWith("video/"))type=resolver.getType(source);
        return type!=null && type.startsWith("video/")?type:"application/octet-stream";
    }

    private static boolean sameDocument(Uri source,Uri destination) {
        if(!destination.getAuthority().equals(source.getAuthority()))return false;
        try {return DocumentsContract.getDocumentId(source).equals(DocumentsContract.getDocumentId(destination));}
        catch(IllegalArgumentException unknown) {return true;}
    }

    private String inspect(Uri uri,boolean expectEmpty) throws IOException {
        String[] columns={Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,
                Document.COLUMN_MIME_TYPE,Document.COLUMN_SIZE};
        try(Cursor c=resolver.query(uri,columns,null,null,null)) {
            if(c==null || !c.moveToFirst() || !DocumentsContract.getDocumentId(uri).equals(c.getString(0))
                    || c.isNull(1) || Document.MIME_TYPE_DIR.equals(c.getString(2))
                    || (expectEmpty && !c.isNull(3) && c.getLong(3)>0))
                throw new IOException("Unexpected destination document");
            if(expectEmpty && (c.isNull(3) || c.getLong(3)<0)) {
                try(InputStream in=resolver.openInputStream(uri)) {
                    if(in==null || in.read()!=-1)throw new IOException("Destination is not empty");
                }
            }
            return c.getString(1);
        }
    }

    /** Returns null on a skipped collision. Progress is cumulative bytes for this file. */
    Result copy(VideoLibrary.Target item,boolean renameDuplicates,BooleanSupplier cancelled,
                LongConsumer progress) throws IOException {
        VerifiedCopy.check(cancelled);
        if(item.uri==null || item.playbackUri==null)throw new IOException("Expected a file");
        VerifiedCopy.Directory before=snapshot(cancelled);
        String requested=before.choose(item.name,renameDuplicates);
        if(requested==null)return null;
        Uri source=item.playbackUri;
        long size=sourceSize(source);
        String type=videoType(source,item.name);
        VerifiedCopy.check(cancelled);
        // SAF createDocument returns a new document, possibly under a provider-adjusted name.
        // Never use a lookup-by-name URI as an output or a cleanup target.
        Uri created=DocumentsContract.createDocument(resolver,parent,type,requested);
        if(created==null || !parent.getAuthority().equals(created.getAuthority())
                || !DocumentsContract.isTreeUri(created)
                || !DocumentsContract.getTreeDocumentId(parent).equals(DocumentsContract.getTreeDocumentId(created))
                || parent.equals(created) || sameDocument(item.uri,created) || sameDocument(source,created))
            throw new IOException("Unsafe destination");
        String name=inspect(created,true);
        if(!before.fresh(DocumentsContract.getDocumentId(created),name))
            throw new IOException("Destination already existed");
        VerifiedCopy.NewFile destination=new VerifiedCopy.NewFile() {
            @Override public OutputStream write() throws IOException {
                return resolver.openOutputStream(created,"w");
            }
            @Override public InputStream read() throws IOException {
                return resolver.openInputStream(created);
            }
            @Override public void discard() throws IOException {
                if(!name.equals(inspect(created,false)) || !DocumentsContract.deleteDocument(resolver,created))
                    throw new IOException("Cannot remove unfinished output");
            }
        };
        if(!renameDuplicates && !VerifiedCopy.Directory.key(name).equals(VerifiedCopy.Directory.key(requested))) {
            // A concurrent creator won the name. Honor the user's skip policy.
            destination.discard();
            return null;
        }
        VerifiedCopy verified=VerifiedCopy.transfer(()->resolver.openInputStream(source),size,destination,
                cancelled,progress);
        return new Result(item.uri,created,name,verified);
    }

    boolean unchanged(VideoLibrary.Target item,Result copy) throws IOException {
        return unchanged(item,copy,()->false);
    }

    boolean unchanged(VideoLibrary.Target item,Result copy,BooleanSupplier cancelled) throws IOException {
        // Verify the actual URI that the caller intends to remove, even if playback used a SAF grant.
        VerifiedCopy.check(cancelled);
        if(!copy.source.equals(item.uri) || !copy.name.equals(inspect(copy.uri,false)))return false;
        long sourceSize=sourceSize(item.uri);
        return (sourceSize<0 || sourceSize==copy.size)
                && copy.verified.matches(()->resolver.openInputStream(copy.uri),cancelled)
                && copy.verified.matches(()->resolver.openInputStream(item.uri),cancelled);
    }
}
