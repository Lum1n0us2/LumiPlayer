package kr.lumi.player;

import android.content.ContentResolver;
import android.content.res.AssetFileDescriptor;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.CancellationSignal;

import java.io.IOException;

/** Read packet timestamps only. Never decode images, retain a URI grant or create a cache file. */
final class FrameSamples {
    private static final int MAX_PACKETS=8192;
    private FrameSamples() {}

    static FrameIndex read(ContentResolver resolver,Uri uri,long anchor,long firstFrame,
                           int width,int height,CancellationSignal signal) throws IOException {
        try(AssetFileDescriptor fd=resolver.openAssetFileDescriptor(uri,"r",signal)) {
            if(fd==null)return null;
            signal.throwIfCanceled();
            MediaExtractor extractor=new MediaExtractor();
            try {
                extractor.setDataSource(fd);
                return read(extractor,anchor,firstFrame,width,height,signal);
            } finally {extractor.release();}
        }
    }

    static FrameIndex read(MediaExtractor source,long anchor,long firstFrame,
                           int width,int height,CancellationSignal signal) {
        int selected=-1,videoCount=0,matches=0;
        for(int i=0;i<source.getTrackCount();i++) {
            MediaFormat format=source.getTrackFormat(i);
            String mime=format.getString(MediaFormat.KEY_MIME);
            if(mime==null || !mime.startsWith("video/"))continue;
            videoCount++;
            if(selected<0)selected=i;
            if(format.containsKey(MediaFormat.KEY_WIDTH) && format.containsKey(MediaFormat.KEY_HEIGHT)
                    && format.getInteger(MediaFormat.KEY_WIDTH)==width && format.getInteger(MediaFormat.KEY_HEIGHT)==height) {
                selected=i;
                matches++;
            }
        }
        if(selected<0 || (videoCount>1 && matches!=1))return null;
        source.selectTrack(selected);
        long first=source.getSampleTime();
        if(first<0)return null;
        // MediaExtractor and Media3 can apply an MP4 edit list differently. Calibrate
        // from the first actual output, never from the requested resume position.
        long offset=firstFrame>=0 && Math.abs(first-firstFrame)<=2_000_000?first-firstFrame:0;
        long rawAnchor=anchor+offset;
        if(rawAnchor>first+500_000)
            source.seekTo(rawAnchor-500_000,MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
        boolean atStart=source.getSampleTime()==first;
        long[] samples=new long[MAX_PACKETS];
        int count=0,beyond=0;
        boolean eof=false;
        // FrameNavigator owns the request deadline and cancels this signal.
        // An independent, shorter timer used to truncate valid long GOPs.
        while(count<MAX_PACKETS) {
            signal.throwIfCanceled();
            long pts=source.getSampleTime();
            if(pts<0){eof=true;break;}
            if((source.getSampleFlags()&MediaExtractor.SAMPLE_FLAG_ENCRYPTED)!=0)
                throw new SecurityException("Encrypted video");
            samples[count++]=pts-offset;
            // Decode order may lead presentation order by several B frames.
            if(pts>rawAnchor+500_000 && ++beyond>=32)break;
            if(!source.advance()){eof=true;break;}
        }
        if(!eof && beyond<32)return null; // Hit the packet budget inside a GOP.
        return new FrameIndex(samples,count,atStart,eof);
    }
}
