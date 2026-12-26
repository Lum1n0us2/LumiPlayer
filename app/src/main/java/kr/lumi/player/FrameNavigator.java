package kr.lumi.player;

import android.net.Uri;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.SystemClock;
import android.widget.Toast;

import androidx.media3.common.Format;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.concurrent.Executor;

/** Main-thread coordinator for one item. Only the bounded timestamp scan runs off-thread. */
@androidx.annotation.OptIn(markerClass=androidx.media3.common.util.UnstableApi.class)
final class FrameNavigator {
    private final PlaybackService owner;
    private final Handler main;
    private final Executor reader;
    private final Uri uri;
    private final FrameClock clock;
    private final ArrayDeque<Integer> taps=new ArrayDeque<>();
    private final Runnable next=this::next,check=this::check,timeout=this::timeout;
    private FrameIndex window;
    private FrameIndex.Step target;
    private CancellationSignal scan;
    private long seekStarted=-1;
    private boolean encrypted;

    FrameNavigator(PlaybackService service,Handler main,Executor reader,Uri uri) {
        this.owner=service;
        this.main=main;
        this.reader=reader;
        this.uri=uri;
        clock=new FrameClock(true);
        // MediaCodecVideoRenderer subtracts getOutputStreamOffsetUs() before this
        // callback. These are media-period timestamps, not the renderer's clock.
        service.output().setVideoFrameMetadataListener((pts,release,format,media)->
                clock.onFrame(pts,release));
    }

    int position() {
        long displayed=clock.displayedUs(System.nanoTime());
        return displayed>=0?(int)Math.min(Integer.MAX_VALUE,displayed/1000):owner.position();
    }

    boolean encrypted() {return encrypted;}

    boolean pending() {
        return !taps.isEmpty() || (seekStarted>=0 && SystemClock.uptimeMillis()-seekStarted<1800
                && clock.displayedUs(System.nanoTime())<0);
    }

    void cancel() {
        if(scan!=null)scan.cancel();
        scan=null;
        main.removeCallbacks(next);
        main.removeCallbacks(check);
        main.removeCallbacks(timeout);
        taps.clear();
        target=null;
    }

    void seeking() {
        clock.seeking();
        seekStarted=SystemClock.uptimeMillis();
    }

    void step(int direction) {
        if(taps.size()>=24)return;
        taps.addLast(direction);
        if(taps.size()==1) {
            main.postDelayed(timeout,2200);
            next();
        }
    }

    private void next() {
        if(taps.isEmpty() || !owner.frameEligible()){cancel();return;}
        ExoPlayer player=owner.output();
        if(player.getPlaybackState()==Player.STATE_BUFFERING || (seekStarted>=0 &&
                SystemClock.uptimeMillis()-seekStarted<300 && clock.displayedUs(System.nanoTime())<0)) {
            main.postDelayed(next,16);
            return;
        }
        int direction=taps.getFirst();
        long displayed=clock.displayedUs(System.nanoTime());
        boolean rendered=displayed>=0;
        long anchor=rendered?displayed:owner.position()*1000L;
        if(window!=null) {
            FrameIndex.Step cached=window.adjacent(anchor,direction,rendered);
            if(cached!=null){move(cached);return;}
        }
        Format f=player.getVideoFormat();
        int width=f==null?0:f.width,height=f==null?0:f.height;
        float fps=f==null?0:f.frameRate;
        long first=clock.firstUs();
        CancellationSignal signal=new CancellationSignal();
        scan=signal;
        main.removeCallbacks(timeout);
        main.postDelayed(timeout,2200);
        reader.execute(()->{
            FrameIndex result=null;
            boolean blocked=false;
            try {
                signal.throwIfCanceled();
                result=FrameSamples.read(owner.getContentResolver(),uri,anchor,first,width,height,signal);
            } catch(SecurityException denied) {
                blocked=true;
            } catch(IOException | RuntimeException unavailable) {
                // Some providers support playback but not a second random-access reader.
            }
            if(signal.isCanceled())return;
            FrameIndex index=result;
            boolean protectedSource=blocked;
            main.post(()->{
                if(signal!=scan)return;
                scan=null;
                if(!owner.frameEligible()){cancel();return;}
                if(protectedSource) {
                    encrypted=true;
                    fail("이 영상의 프레임을 읽을 수 없습니다.");
                    return;
                }
                window=index;
                FrameIndex.Step found=index==null?null:index.adjacent(anchor,direction,rendered);
                if(found==null)found=FrameIndex.estimate(anchor,direction,fps,owner.duration());
                move(found);
            });
        });
    }

    private void move(FrameIndex.Step step) {
        if(step==null){fail("프레임 이동을 지원하지 않는 영상입니다.");return;}
        if(step.timeUs==FrameIndex.EDGE) {
            fail(taps.getFirst()<0?"첫 프레임입니다.":"마지막 프레임입니다.");
            return;
        }
        if(step.timeUs<0 || step.timeUs/1000>=Integer.MAX_VALUE) {
            fail("프레임의 위치를 확인할 수 없습니다.");
            return;
        }
        main.removeCallbacks(timeout);
        target=step;
        owner.seekFrame(step.seekMs(owner.position()),(int)(step.timeUs/1000));
        if(target==null)return;
        main.postDelayed(check,24);
        main.postDelayed(timeout,2000);
    }

    // Never advance the next tap from a guessed frame duration or a stale seek position.
    private void check() {
        if(target==null || !owner.frameEligible()){cancel();return;}
        long displayed=clock.displayedUs(System.nanoTime());
        if(displayed<0 || owner.output().getPlaybackState()==Player.STATE_BUFFERING) {
            main.postDelayed(check,16);
            return;
        }
        main.removeCallbacks(timeout);
        if(target.approximate || !target.matches(displayed))notice("근사 이동");
        target=null;
        taps.removeFirst();
        owner.frameDisplayed();
        if(!taps.isEmpty()) {
            main.post(next);
            main.postDelayed(timeout,2200);
        }
    }

    private void timeout() {
        if(owner.frameEligible())notice(target==null?"프레임 위치를 확인할 수 없습니다.":"근사 이동 · 실제 프레임 확인 불가");
        cancel();
    }

    private void notice(String text) {Toast.makeText(owner,text,Toast.LENGTH_SHORT).show();}
    private void fail(String message) {notice(message);cancel();}
}
