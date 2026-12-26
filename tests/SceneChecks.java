package kr.lumi.player;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;

final class SceneChecks {
    private static void scrub() {
        FineSeek touch=new FineSeek(100000,500,2,250,300);
        assert touch.move(250,300)==50000;
        assert touch.move(260,300)==52000 && touch.divisor()==1;
        assert touch.move(260,220)==52000 && touch.divisor()==4;
        assert touch.move(300,220)==54000;
        assert touch.move(300,140)==54000 && touch.divisor()==10;
        assert touch.move(260,140)==53200;
        assert touch.move(260,60)==53200 && touch.divisor()==100;
        assert touch.move(270,60)==53220;
        assert touch.move(270,300)==53220;
        assert touch.move(1000,300)==100000;
        assert touch.move(-100,300)==0;
        assert new FineSeek(0,0,0,100,0).move(0,-300)==0;
    }

    private static void geometry() {
        SceneBounds landscape=new SceneBounds(1920,1080,0,437.5,720,405,720,1280,false);
        assert landscape.width==1920 && landscape.height==1080;
        assert landscape.left==0 && landscape.top==0 && landscape.right==1920 && landscape.bottom==1080;
        SceneBounds portrait=new SceneBounds(1080,1920,437.5,0,405,720,1280,720,false);
        assert portrait.width==1080 && portrait.height==1920;
        SceneBounds zoom=new SceneBounds(1920,1080,-640,-360,1280,720,640,360,false);
        assert zoom.width==960 && zoom.height==540 && zoom.left==960 && zoom.top==540;
        SceneBounds thumbnail=new SceneBounds(3840,2160,-960,0,1920,1080,960,1080,true);
        assert thumbnail.width==284 && thumbnail.height==320 && thumbnail.left==1920;
        SceneBounds high=new SceneBounds(7680,4320,0,0,1920,1080,1920,1080,false);
        assert high.width==3840 && high.height==2160;
        try {new SceneBounds(0,0,0,0,0,0,100,100,false);throw new AssertionError("missing frame");}
        catch(IllegalArgumentException expected) {}
    }

    private static final class Fault implements SceneStore.Destination {
        final int at;
        boolean discarded,published;
        Fault(int at){this.at=at;}
        private void check(int point) throws IOException {
            if(at==point)throw new IOException("storage full");
        }
        public OutputStream open() throws IOException {
            check(1);
            if(at==2)return null;
            return new ByteArrayOutputStream(){
                @Override public void flush() throws IOException {check(5);}
                @Override public void close() throws IOException {check(6);}
            };
        }
        public void publish() throws IOException {check(7);published=true;}
        public void discard(){discarded=true;}
    }
    public static void main(String[] args) throws Exception {
        scrub();
        geometry();
        java.nio.file.Path file=java.nio.file.Files.createTempFile("lumi-capture-",".png");
        try {
            byte[] png=java.util.Base64.getDecoder().decode(
                    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/p9sAAAAASUVORK5CYII=");
            java.nio.file.Files.write(file,png);
            try(java.io.RandomAccessFile data=new java.io.RandomAccessFile(file.toFile(),"rw")) {
                SceneGallery.checkPng(data.getChannel());
                data.setLength(png.length-1);
                try {SceneGallery.checkPng(data.getChannel());throw new AssertionError("truncated PNG");}
                catch(IOException expected) {}
            }
        } finally {java.nio.file.Files.delete(file);}
        for(int i=0;i<=7;i++) {
            Fault dest=new Fault(i);
            try {
                SceneStore.save(dest,out->{out.write(1);dest.check(3);return dest.at!=4;});
                assert i==0 && dest.published && !dest.discarded;
            } catch(IOException expected) {assert i>0 && dest.discarded && !dest.published;}
        }
        System.out.println("Fine seek, portrait/landscape, zoom, scale and failed scene write cleanup passed.");
    }
}
