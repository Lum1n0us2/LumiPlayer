package kr.lumi.player;

import java.io.FilterInputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.Random;

/** Exercise the same copy/verification transaction as SAF with local files and injected faults. */
final class TransferChecks {
    private enum Fault {NONE, FULL, REVOKED, DETACHED, CORRUPT, CANCEL, CANCEL_READBACK, SHORT}

    private static final class Output implements VerifiedCopy.NewFile {
        final Path fresh;
        final Fault fault;
        long progress;
        boolean discarded,cancelled;

        Output(Path path,Fault fault) throws IOException {
            fresh=Files.createFile(path);
            this.fault=fault;
        }

        @Override public OutputStream write() throws IOException {
            return new FilterOutputStream(Files.newOutputStream(fresh)) {
                @Override public void write(byte[] bytes,int off,int len) throws IOException {
                    if(progress>0 && fault==Fault.FULL)throw new IOException("No space left on device");
                    if(progress>0 && fault==Fault.REVOKED)throw new SecurityException("Grant revoked");
                    out.write(bytes,off,len);
                }
            };
        }

        @Override public InputStream read() throws IOException {
            return new FilterInputStream(Files.newInputStream(fresh)) {
                @Override public int read(byte[] bytes,int off,int len) throws IOException {
                    int count=in.read(bytes,off,len);
                    if(count>0 && fault==Fault.CORRUPT)bytes[off]^=1;
                    if(fault==Fault.CANCEL_READBACK)cancelled=true;
                    return count;
                }
            };
        }

        @Override public void discard() throws IOException {
            assert !discarded;
            discarded=true;
            if(fault==Fault.REVOKED)throw new SecurityException("Provider unavailable");
            Files.delete(fresh);
        }

        void advanced(long count) {
            assert count>progress;
            progress=count;
            if(fault==Fault.CANCEL)cancelled=true;
        }
    }

    public static void main(String[] args) throws Exception {
        VerifiedCopy.Directory directory=new VerifiedCopy.Directory();
        String name="여행.mp4";
        directory.add("old",name);
        directory.add("old1","여행 (1).mp4");
        assert !directory.fresh("old","unrelated.mp4");
        assert !directory.fresh("other",Normalizer.normalize("여행.MP4",Normalizer.Form.NFD));
        assert directory.choose("여행.MP4",false)==null;
        String free=directory.choose(name,true);
        assert free.equals("여행 (2).mp4");
        assert directory.fresh("new",free);
        String longName="한".repeat(83)+".mkv";
        directory.add("long",longName);
        String numbered=directory.choose(longName,true);
        assert numbered.endsWith(" (1).mkv") && numbered.getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=255;
        try {
            directory.choose("../invalid.mp4",true);
            throw new AssertionError("Unexpected subpath");
        } catch(IOException expected) { /* No user-provided subpaths. */ }

        byte[] data=new byte[700_001],older={1,3,5};
        new Random(17).nextBytes(data);
        Path root=Files.createTempDirectory("lumi-transfer");
        Path source=Files.write(root.resolve("source.mp4"),data);
        Path existing=Files.write(root.resolve(name),older);
        Path target=root.resolve(free);
        try {
            for(Fault fault:Fault.values()) {
                Output out=new Output(target,fault);
                VerifiedCopy.Source input=()->new FilterInputStream(Files.newInputStream(source)) {
                    @Override public int read(byte[] bytes,int off,int len) throws IOException {
                        if(out.progress>0 && fault==Fault.DETACHED)throw new IOException("SD card removed");
                        if(out.progress>0 && fault==Fault.SHORT)return -1;
                        return in.read(bytes,off,len);
                    }
                };
                try {
                    VerifiedCopy result=VerifiedCopy.transfer(input,data.length,out,()->out.cancelled,out::advanced);
                    assert fault==Fault.NONE && !out.discarded;
                    assert result.size==data.length && out.progress==data.length;
                    assert Arrays.equals(result.digest,MessageDigest.getInstance("SHA-256").digest(data));
                    assert result.matches(input,()->false) && result.matches(out,()->false);
                    byte[] replacement=data.clone();
                    replacement[0]^=1;
                    assert !result.matches(()->new java.io.ByteArrayInputStream(replacement),()->false);
                    Files.write(target,replacement);
                    assert !result.matches(out,()->false);
                    assert !out.discarded && Files.exists(target);
                } catch(IOException | SecurityException expected) {
                    assert fault!=Fault.NONE && out.discarded;
                    assert (expected instanceof InterruptedIOException)==
                            (fault==Fault.CANCEL || fault==Fault.CANCEL_READBACK);
                    if(fault==Fault.REVOKED) {
                        assert expected instanceof SecurityException && expected.getSuppressed().length==1;
                    } else assert !Files.exists(target);
                }
                assert Arrays.equals(Files.readAllBytes(source),data);
                assert Arrays.equals(Files.readAllBytes(existing),older);
                Files.deleteIfExists(target);
            }
        } finally {
            Files.deleteIfExists(target);
            Files.deleteIfExists(source);
            Files.deleteIfExists(existing);
            Files.delete(root);
        }
        System.out.println("Transfer checks passed: collisions, low space, revoked grant, removed SD card, cancellation and readback.");
    }
}
