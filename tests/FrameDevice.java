package kr.lumi.player;

import android.media.MediaExtractor;
import android.os.CancellationSignal;

import java.io.BufferedReader;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.List;

/** app_process check. Pass pairs of MP4 files and sorted reference PTS (one µs integer per line). */
public final class FrameDevice {
    public static void main(String[] args) throws Exception {
        if(args.length==0 || args.length%2!=0)throw new IllegalArgumentException("video and PTS pairs required");
        for(int n=0;n<args.length;n+=2) {
            List<Long> expected=new ArrayList<>();
            try(BufferedReader input=new BufferedReader(new FileReader(args[n+1]))) {
                String line;
                while((line=input.readLine())!=null)expected.add(Long.parseLong(line.trim()));
            }
            int checked=0;
            for(int i=0;i<expected.size();i+=Math.max(1,expected.size()/24)) {
                MediaExtractor extractor=new MediaExtractor();
                FrameIndex index;
                try {
                    extractor.setDataSource(args[n]);
                    index=FrameSamples.read(extractor,expected.get(i),expected.get(0),0,0,new CancellationSignal());
                } finally {extractor.release();}
                if(index==null)throw new AssertionError(args[n]+" no packet window for frame "+i);
                for(int direction:new int[]{-1,1}) {
                    int j=i+direction;
                    FrameIndex.Step step=index.adjacent(expected.get(i),direction,true);
                    boolean boundary=j<0 || j>=expected.size();
                    if(step==null || step.approximate || (boundary?step.timeUs!=FrameIndex.EDGE:!step.matches(expected.get(j))))
                        throw new AssertionError(args[n]+" frame "+i+" → "+j+" PTS="+(step==null?"?":step.timeUs));
                    checked++;
                }
            }
            System.out.println(args[n]+": "+checked+" forward and reverse PTS checks passed");
        }
    }
}
