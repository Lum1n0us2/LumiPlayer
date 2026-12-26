package kr.lumi.player;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** Run without Android storage permissions or actual user media. */
final class LibraryIndexChecks {
    private static byte[] unexpected() {throw new AssertionError("Unexpected decode");}

    public static void main(String[] args) throws Exception {
        MediaIndex.Delta delta=new MediaIndex.Delta();
        for(long id=0;id<50000;id++)delta.remember(id,100L,1024);
        for(long id=1;id<=50000;id++)delta.visit(id,id==34?101:100,id==44?2048:1024);
        assert delta.previous.keySet().equals(Set.of(0L));
        assert delta.changed.equals(Arrays.asList(34L,44L,50000L));

        File root=Files.createTempDirectory("lumi-thumbnails").toFile();
        try {
            ThumbnailCache cache=new ThumbnailCache(root,5,10);
            cache.retain(Set.of("one","two","three"));
            byte[] a={1,2,3,4},b={5,6,7,8},c={9,10,11,12};
            assert cache.get("one",false,()->a)==a;
            assert cache.get("one",false,LibraryIndexChecks::unexpected)==a;
            assert cache.get("one",true,()->b)==b;
            cache.trimMemory();
            assert Arrays.equals(a,cache.get("one",false,LibraryIndexChecks::unexpected));
            assert cache.get("two",false,()->c)==c;
            assert cache.bytes()==8;
            assert !new File(root,"one.large.jpg").exists();
            ThumbnailCache restart=new ThumbnailCache(root,5,10);
            restart.retain(Set.of("two","three"));
            assert restart.bytes()==4;
            assert Arrays.equals(c,restart.get("two",false,LibraryIndexChecks::unexpected));
            assert restart.get("one",false,LibraryIndexChecks::unexpected)==null;
            CountDownLatch started=new CountDownLatch(1),release=new CountDownLatch(1);
            FutureTask<byte[]> stale=new FutureTask<>(()->restart.get("three",false,()->{
                started.countDown();
                try {release.await(3,TimeUnit.SECONDS);}
                catch(InterruptedException e){throw new AssertionError(e);}
                return a;
            }));
            new Thread(stale).start();
            assert started.await(3,TimeUnit.SECONDS);
            restart.privateMode(true);
            release.countDown();
            assert stale.get()==null;
            assert restart.get("three",false,LibraryIndexChecks::unexpected)==null;
            assert restart.bytes()==4 && !new File(root,"three.jpg").exists();
            restart.privateMode(false);
            assert restart.get("three",false,()->a)==a;
            restart.clear();
            assert restart.bytes()==0 && root.list().length==0;
        } finally {
            for(File file:root.listFiles())Files.deleteIfExists(file.toPath());
            Files.deleteIfExists(root.toPath());
        }
        System.out.println("50k media diff, thumbnail variants, eviction, restart and in-flight invalidation passed.");
    }
}
