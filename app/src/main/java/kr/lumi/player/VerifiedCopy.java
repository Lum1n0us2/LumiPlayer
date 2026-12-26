package kr.lumi.player;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;

/** Bounded-memory copy and readback. The source never exposes a write or delete operation. */
final class VerifiedCopy {
    interface Source {
        InputStream read() throws IOException;
    }
    interface NewFile extends Source {
        OutputStream write() throws IOException;
        void discard() throws IOException;
    }

    static final class Directory {
        private final Set<String> ids=new HashSet<>(),names=new HashSet<>();

        static String key(String name) {
            return Normalizer.normalize(name,Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
        }

        void add(String id,String name) {
            ids.add(id);
            names.add(key(name));
        }

        boolean fresh(String id,String name) {
            return !ids.contains(id) && !names.contains(key(name));
        }

        String choose(String name,boolean rename) throws IOException {
            if(name==null || name.isEmpty() || name.equals(".") || name.equals("..")
                    || name.indexOf('/')>=0 || name.indexOf('\\')>=0 || name.indexOf(0)>=0)
                throw new IOException("Invalid file name");
            if(!names.contains(key(name)))return name;
            if(!rename)return null;
            int dot=name.lastIndexOf('.');
            String base=dot>0?name.substring(0,dot):name,extension=dot>0?name.substring(dot):"";
            for(int n=1;;n++) {
                String suffix=" ("+n+")"+extension;
                while((base+suffix).getBytes(StandardCharsets.UTF_8).length>255) {
                    if(base.isEmpty())throw new IOException("File name too long");
                    base=base.substring(0,base.offsetByCodePoints(base.length(),-1));
                }
                if(!names.contains(key(base+suffix)))return base+suffix;
            }
        }
    }

    final long size;
    final byte[] digest;

    private VerifiedCopy(long size,byte[] digest) {
        this.size=size;
        this.digest=digest;
    }

    static void check(BooleanSupplier cancelled) throws InterruptedIOException {
        if(cancelled.getAsBoolean() || Thread.currentThread().isInterrupted())
            throw new InterruptedIOException("Transfer cancelled");
    }

    private static VerifiedCopy stream(InputStream in,OutputStream out,long expected,
                                       BooleanSupplier cancelled,LongConsumer progress) throws IOException {
        if(in==null)throw new IOException("No input stream");
        MessageDigest hash;
        try {hash=MessageDigest.getInstance("SHA-256");}
        catch(NoSuchAlgorithmException impossible) {throw new AssertionError(impossible);}
        long total=0;
        byte[] buffer=new byte[128*1024];
        for(;;) {
            check(cancelled);
            int count=in.read(buffer);
            if(count<0)break;
            if(count==0 || (expected>=0 && count>expected-total))throw new IOException("Unexpected size");
            check(cancelled);
            if(out!=null)out.write(buffer,0,count);
            hash.update(buffer,0,count);
            total+=count;
            if(progress!=null)progress.accept(total);
        }
        if(total==0 || (expected>=0 && total!=expected))throw new IOException("Incomplete file");
        return new VerifiedCopy(total,hash.digest());
    }

    boolean matches(Source file,BooleanSupplier cancelled) throws IOException {
        check(cancelled);
        VerifiedCopy current;
        try(InputStream in=file.read()) {
            current=stream(in,null,size,cancelled,null);
        }
        check(cancelled);
        return current.size==size && MessageDigest.isEqual(current.digest,digest);
    }

    static VerifiedCopy transfer(Source source,long expected,NewFile target,
                                 BooleanSupplier cancelled,LongConsumer progress) throws IOException {
        try {
            check(cancelled);
            VerifiedCopy copy;
            try(InputStream in=source.read();OutputStream out=target.write()) {
                if(out==null)throw new IOException("No output stream");
                copy=stream(in,out,expected,cancelled,progress);
                out.flush();
            }
            // Some document providers do not publish a size. Reopen the source in that case.
            if(!copy.matches(target,cancelled) || (expected<0 && !copy.matches(source,cancelled)))
                throw new IOException("Content verification failed");
            return copy;
        } catch(IOException | RuntimeException failure) {
            try {target.discard();}
            catch(IOException | RuntimeException unavailable) {
                if(unavailable!=failure)failure.addSuppressed(unavailable);
            }
            throw failure;
        }
    }
}
