package kr.lumi.player;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.Toast;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.ExoTimeoutException;
import androidx.media3.exoplayer.PlayerMessage;
import androidx.media3.exoplayer.analytics.AnalyticsListener;

import java.io.FileNotFoundException;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** One player for the activity and audio-only playback. All callbacks run on the main thread. */
@androidx.annotation.OptIn(markerClass=androidx.media3.common.util.UnstableApi.class)
public final class PlaybackService extends Service {
    interface Listener {
        boolean screenVisible();
        void track(VideoLibrary.Target item,int start);
        void historyChanged(String id);
        void changed();
        void timerExpired();
        void close(boolean failed);
    }
    final class LocalBinder extends Binder {
        PlaybackService service() {return PlaybackService.this;}
    }
    private static final String CHANNEL="playback", PLAY="play", PAUSE="pause", STOP="stop";
    private static final String PREVIOUS="previous",NEXT="next";
    private static final int NOTIFICATION=7;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final AudioAttributes attributes=new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build();
    private final AudioFocusRequest focus=new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attributes).setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener(this::focusChanged,main).build();
    private final AudioInterruption interruption=new AudioInterruption();
    private final PlaybackProgress progress=new PlaybackProgress();
    private final Runnable checkpoint=this::checkpoint;
    private final Runnable lockTimer=this::scheduleLock;
    private final AlarmManager.OnAlarmListener lockAlarm=this::scheduleLock;
    private boolean alarmScheduled,locking;
    private final BroadcastReceiver headphones=new BroadcastReceiver() {
        @Override public void onReceive(Context context,Intent intent) {
            if(AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction()))pause();
        }
    };
    private ExoPlayer player;
    private final ThreadPoolExecutor frameReader=new ThreadPoolExecutor(0,1,30,TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1),new ThreadPoolExecutor.DiscardOldestPolicy());
    private FrameNavigator frames;
    private PlaybackInfo info;
    private CaptionRenderers renderers;
    private MediaSession session;
    private long transportId;
    private Listener listener;
    private SharedPreferences options;
    private VideoLibrary library;
    private PlaybackQueue queue;
    private Throwable failure;
    private int startPosition;
    private int pointA=-1,pointB=-1;
    private PlayerMessage atB;
    private long sleepAt;
    private final Runnable sleep=this::checkTimer;
    private String id,recordId,title,pendingAudio;
    private boolean privatePlayback;
    private boolean prepared,ended,foreground,hasAudio,background,muted,focused;
    private boolean startWhenReady,skipFailures;
    private float speed=1f,appliedSpeed=1f;
    private boolean boosting;
    private float previousSpeed=1f;
    private long speedChangeAt;
    private boolean retryingSpeed;
    final java.util.Set<String> temporaryMarks=new java.util.HashSet<>();
    private boolean recoveredDetach;

    @Override public void onCreate() {
        super.onCreate();
        options=Records.open(this);
    }
    @Override public void onConfigurationChanged(android.content.res.Configuration config) {
        super.onConfigurationChanged(config);
        savePosition();
    }
    @Override public IBinder onBind(Intent intent) {return new LocalBinder();}
    void observe(Listener callback) {listener=callback;}

    private void cancelLockTimer() {
        main.removeCallbacks(lockTimer);
        if(alarmScheduled) {
            getSystemService(AlarmManager.class).cancel(lockAlarm);
            alarmScheduled=false;
        }
    }

    void scheduleLock() {
        cancelLockTimer();
        if(locking || id==null)return;
        long delay=PrivacyGate.remaining(this);
        if(delay<0)return;
        if(delay==0){lockNow();return;}
        // Handler time excludes deep sleep. A process-bound alarm also covers
        // a paused media notification when the player's wake lock is inactive.
        main.postDelayed(lockTimer,delay);
        try {
            getSystemService(AlarmManager.class).setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime()+delay,"LumiPlayer:lock",lockAlarm,main);
            alarmScheduled=true;
        } catch(SecurityException denied) {
            // Don't leave title or controls accessible past the deadline.
            lockNow();
        }
    }

    private boolean rejectLocked() {
        if(locking)return true;
        if(!PrivacyGate.locked(this))return false;
        lockNow();
        return true;
    }

    private boolean rejectCallback(ExoPlayer source) {
        if(source!=player || locking)return true;
        if(!PrivacyGate.locked(this))return false;
        // A surface callback can run inside ViewGroup visibility dispatch.
        // Silence now, then remove views after that traversal has completed.
        source.setVolume(0f);
        main.postAtFrontOfQueue(lockTimer);
        return true;
    }

    void lockNow() {
        if(locking)return;
        cancelLockTimer();
        if(id==null && player==null && session==null)return;
        locking=true;
        try {
            startWhenReady=false;
            if(player!=null) {
                player.setVolume(0f);
                player.pause();
            }
            leaveForeground();
            abandonFocus();
            close(false);
        } finally {
            // Also terminate if the activity has just unbound or ignored its callback.
            if(id!=null || player!=null)release();
            locking=false;
        }
    }

    String id() {return id;}
    Throwable failure() {return failure;}
    List<String> activeOrder() {
        return queue!=null && queue.retainListed(this::available)?queue.snapshot():Collections.emptyList();
    }
    int failedCount() {return queue==null?0:queue.failures();}
    boolean available(String key) {
        return key!=null && library!=null && (ExternalVideo.temporary(key)
                ?key.equals(id) && library.find(key)!=null:library.listed(key));
    }
    private String neighbor(int direction) {
        if(queue==null || privatePlayback)return null;
        String key=queue.neighbor(direction);
        if(key==null || available(key))return key;
        return queue.retainListed(this::available)?queue.neighbor(direction):null;
    }
    String nextInQueue() {return neighbor(1);}
    void reorder(int from,int to) {
        if(queue==null || temporary() || rejectLocked())return;
        queue.reorder(from,to);
        changed();
    }
    void enqueue(String key,boolean next) {
        if(queue==null || temporary() || !available(key) || rejectLocked())return;
        queue.enqueue(key,next);
        changed();
    }
    void removeQueued(String key) {
        if(queue==null || privatePlayback || rejectLocked())return;
        String current=queue.remove(key);
        if(current==null)close(false);
        else if(!id.equals(current)){savePosition();load(0);}
        else changed();
    }
    void selectQueued(String key) {
        if(queue==null || temporary() || !available(key) || rejectLocked())return;
        if(queue.select(key)){savePosition();load(0);}
    }
    boolean temporary() {return recordId==null;}
    boolean privatePlayback() {return privatePlayback;}
    int retryPosition() {return !temporary() && progress.started()?PlaybackHistory.position(options,recordId):startPosition;}
    boolean ready() {return prepared;}
    boolean ended() {return ended;}
    boolean playing() {return prepared && !ended && player.getPlayWhenReady();}
    boolean backgroundActive() {return foreground && !muted && !ended;}
    int duration() {return prepared?(int)Math.max(0,player.getDuration()):0;}
    int position() {return prepared?(int)Math.max(0,player.getCurrentPosition()):0;}
    int framePosition() {return !prepared || frames==null?position():frames.position();}
    boolean framePending() {return frames!=null && frames.pending();}
    boolean captureProtected() {
        return !prepared || locking || PrivacyGate.locked(this) || info==null
                || frames==null || frames.encrypted() || info.protectedContent(player);
    }
    String playbackInfo() {
        if(!prepared || info==null || locking || PrivacyGate.locked(this))return "확인 불가";
        return info.describe(player.getVideoFormat(),player.getAudioFormat(),duration());
    }

    boolean frameEligible() {
        return prepared && !playing() && listener!=null && listener.screenVisible()
                && player.isCurrentMediaItemSeekable() && !captureProtected();
    }

    void stepFrame(int direction) {
        if((direction!=1 && direction!=-1) || rejectLocked())return;
        if(!frameEligible()) {
            if(listener!=null && listener.screenVisible())Toast.makeText(this,
                    playing()?"일시 정지한 뒤 프레임을 이동하세요.":"이 영상에서는 프레임 이동을 사용할 수 없습니다.",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        frames.step(direction);
    }

    void frameDisplayed() {changed();}
    ExoPlayer output() {return player;}
    float speed() {return speed;}
    boolean muted() {return muted;}
    int mode() {return queue==null?PlaybackQueue.STOP:queue.mode();}
    boolean canMove(int direction) {return neighbor(direction)!=null;}
    void mode(int next) {
        if(queue==null || privatePlayback || rejectLocked())return;
        queue.mode(next);
        changed();
    }

    void open(VideoLibrary source,List<String> order,String key,int start) {
        open(source,order,key,start,false);
    }

    void open(VideoLibrary source,List<String> order,String key,int start,boolean fromSavedList) {
        open(source,order,key,start,fromSavedList,false);
    }

    void openPrivate(VideoLibrary source,String key) {
        open(source,Collections.singletonList(key),key,0,false,true);
    }

    private void open(VideoLibrary source,List<String> order,String key,int start,boolean fromSavedList,
                      boolean privately) {
        if(rejectLocked())return;
        release();
        id=key;
        privatePlayback=privately;
        startPosition=start;
        library=source;
        if(!available(key)){close(false);return;}
        queue=new PlaybackQueue(ExternalVideo.temporary(key)?Collections.singletonList(key):order,
                key,!privately && options.getBoolean("autoNext",true));
        if(!queue.retainListed(this::available)){close(false);return;}
        background=!privately && options.getBoolean("backgroundAudio",false);
        muted=false;
        scheduleLock();
        if(id==null)return;
        try {
            renderers=new CaptionRenderers(this);
            ExoPlayer mp=new ExoPlayer.Builder(this,renderers).setUsePlatformDiagnostics(!privately).build();
            player=mp;
            info=new PlaybackInfo();
            mp.addAnalyticsListener(info);
            // The service owns audio focus, including mute and headphone disconnects.
            mp.setAudioAttributes(new androidx.media3.common.AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),false);
            mp.addAnalyticsListener(new AnalyticsListener() {
                @Override public void onAudioPositionAdvancing(EventTime eventTime,long playoutStartSystemTimeMs) {
                    // A background playlist can start a track with no video surface attached.
                    if(rejectCallback(mp) || !hasAudio || muted)return;
                    if(!mp.getCurrentTracks().isTypeSelected(C.TRACK_TYPE_VIDEO)
                            || (foreground && (listener==null || !listener.screenVisible())))
                        outputStarted();
                }
            });
            mp.addListener(new Player.Listener() {
                @Override public void onRenderedFirstFrame() {
                    if(!rejectCallback(mp))outputStarted();
                }
                @Override public void onIsPlayingChanged(boolean playing) {
                    if(rejectCallback(mp))return;
                    if(playing && mp.isPlaying()) {
                        boolean first=progress.observe(true,false);
                        if(first)playbackStarted();
                        checkpoint(first);
                    } else {
                        main.removeCallbacks(checkpoint);
                        if(mp.getPlaybackState()==Player.STATE_BUFFERING)savePosition();
                    }
                }
                @Override public void onPlaybackParametersChanged(androidx.media3.common.PlaybackParameters parameters) {
                    // Wait until the setter returns before checking for asynchronous clamping.
                    String track=id;
                    main.post(()->{
                        if(mp==player && track.equals(id) && prepared && speedChangeAt!=0
                                && mp.getPlaybackParameters().speed!=appliedSpeed)
                            restoreSpeed();
                    });
                }
                @Override public void onVideoSizeChanged(VideoSize size) {
                    if(!rejectCallback(mp) && listener!=null)listener.changed();
                }
                @Override public void onTracksChanged(Tracks tracks) {
                    if(mp!=player)return;
                    hasAudio=tracks.isTypeSelected(C.TRACK_TYPE_AUDIO);
                    if(pendingAudio!=null && tracks.containsType(C.TRACK_TYPE_AUDIO)) {
                        TrackSelectionOverride choice=AudioChoice.resolve(pendingAudio,tracks);
                        pendingAudio=null;
                        if(choice!=null)mp.setTrackSelectionParameters(mp.getTrackSelectionParameters()
                                .buildUpon().setOverrideForType(choice).build());
                    }
                }
                @Override public void onPlaybackStateChanged(int state) {
                    if(rejectCallback(mp))return;
                    if(state==Player.STATE_READY && !prepared) {
                        prepared=true;
                        renderers.durationUs=duration()*1000L;
                        if(startPosition>0 && startPosition<duration()) {
                            // A paused first frame can be rendered before READY, even when
                            // reopening at a saved position. Only retain its timeline origin.
                            if(frames!=null)frames.seeking();
                            mp.seekTo(startPosition);
                        }
                        // An audio playlist can advance to a silent clip while the screen is off.
                        if(!hasAudio) {
                            abandonFocus();
                            if(listener==null || !listener.screenVisible())startWhenReady=false;
                            leaveForeground();
                        } else if(session!=null)updateMetadata();
                        if(startWhenReady)play();else changed();
                    } else if(state==Player.STATE_ENDED && !ended) {
                        // Finish dispatching the old item's callbacks before changing tracks.
                        main.post(()->{
                            if(mp==player && !ended && mp.getPlaybackState()==Player.STATE_ENDED)
                                finishTrack();
                        });
                    }
                }
                @Override public void onPlayerError(PlaybackException error) {
                    // Surface teardown can report errors during ViewGroup visibility dispatch.
                    // Never remove the player views from inside that traversal.
                    main.post(()->{
                        if(mp!=player || mp.getPlayerError()!=error || rejectLocked())return;
                        if(!recoveredDetach && error.getCause() instanceof ExoTimeoutException timeout
                                && timeout.timeoutOperation==ExoTimeoutException.TIMEOUT_OPERATION_DETACH_SURFACE) {
                            // A slow decoder detached while the file picker was opening.
                            // Reuse the current item, position, tracks and playWhenReady.
                            recoveredDetach=true;
                            mp.prepare();
                            return;
                        }
                        // A codec may reject a new operating rate only on its worker thread.
                        if(!retryingSpeed && prepared && speedChangeAt!=0 && appliedSpeed!=previousSpeed
                                && SystemClock.elapsedRealtime()-speedChangeAt<3000
                                && error instanceof androidx.media3.exoplayer.ExoPlaybackException ex
                                && ex.type==androidx.media3.exoplayer.ExoPlaybackException.TYPE_RENDERER) {
                            retryingSpeed=true;
                            restoreSpeed();
                            mp.prepare();
                            return;
                        }
                        fail(error);
                    });
                }
            });
            load(start,fromSavedList,true);
        } catch(RuntimeException e) {fail(e);}
    }

    private void load(int start) {load(start,true,true);}

    private void load(int start,boolean skip,boolean playWhenReady) {
        if(rejectLocked() || queue==null)return;
        if(frames!=null)frames.cancel();
        frames=null;
        temporaryMarks.clear();
        skipFailures=skip;
        startWhenReady=playWhenReady;
        main.removeCallbacks(checkpoint);
        if(interrupted())abandonFocus();
        progress.reset();
        prepared=ended=boosting=hasAudio=false;
        retryingSpeed=recoveredDetach=false;
        speedChangeAt=0;
        player.pause();
        id=queue.current();
        recordId=PlaybackHistory.recordId(id,privatePlayback);
        startPosition=start;
        if(!available(id)){fail(new FileNotFoundException());return;}
        VideoLibrary.Target item=library.target(id);
        if(item==null || item.playbackUri==null) {fail(new FileNotFoundException());return;}
        try {prepare(item,start);}
        catch(RuntimeException error) {fail(error);}
    }

    private void prepare(VideoLibrary.Target item,int start) {
        clearLoop();
        title=privatePlayback?null:item.name;
        float fallback=Controls.defaultSpeed(options);
        speed=temporary()?fallback:options.getFloat("speed:"+id,fallback);
        if(!PlaybackSpeed.valid(speed))speed=fallback;
        renderers.durationUs=renderers.delayUs=0;
        pendingAudio=null;
        renderers.audioOffset=new AudioOffset.Request(temporary()?0:options.getInt("audio:sync:"+id,0));
        String language=options.getString("caption:language","ko");
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                .clearOverrides().setTrackTypeDisabled(C.TRACK_TYPE_TEXT,false)
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO,false)
                .setPreferredTextLanguage(language.isEmpty()?null:language)
                .setSelectUndeterminedTextLanguage(false).build());
        player.setMediaItem(MediaItem.fromUri(item.playbackUri));
        info.track(item.name,library.size(id));
        frames=new FrameNavigator(this,main,frameReader,item.playbackUri);
        if(!temporary())pendingAudio=options.getString("audio:track:"+id,null);
        if(listener!=null)listener.track(item,start);
        player.prepare();
    }

    private void fail(Throwable error) {
        savePosition();
        main.removeCallbacks(checkpoint);
        prepared=false;
        PlaybackQueue failedQueue=queue;
        boolean canSkip=player!=null && !privatePlayback && skipFailures && (!progress.started() || mode()!=PlaybackQueue.STOP);
        String next=canSkip?queue.afterFailure():null;
        if(next!=null) {
            // Missing documents can fail synchronously. Yield between attempts so a
            // large invalid playlist cannot overflow the stack or block shutdown.
            main.post(()->{
                if(failedQueue==queue && next.equals(queue.current()))load(0,true,startWhenReady);
            });
            return;
        }
        failure=error;
        if(failedCount()>0)
            Toast.makeText(this,"동영상 "+failedCount()+"개를 재생할 수 없어 멈췄습니다",Toast.LENGTH_LONG).show();
        close(true);
    }

    private void outputStarted() {
        if(progress.observe(player.isPlaying(),true)) {
            playbackStarted();
            checkpoint(true);
        }
    }

    private void playbackStarted() {
        skipFailures=true;
        queue.started();
        // "Previous" in shuffle becomes available when the first output is confirmed.
        if(session!=null)changed();
        if(queue.failures()>0)
            Toast.makeText(this,"재생할 수 없는 동영상 "+queue.failures()+"개를 건너뛰었습니다",Toast.LENGTH_SHORT).show();
    }

    private void checkpoint() {checkpoint(false);}
    private void checkpoint(boolean firstOutput) {
        main.removeCallbacks(checkpoint);
        if(!prepared || !progress.started() || !player.isPlaying() || rejectLocked() || temporary())return;
        long deadline=SystemClock.uptimeMillis()+PlaybackProgress.interval(appliedSpeed);
        savePosition(firstOutput);
        main.postAtTime(checkpoint,deadline);
    }

    private void savePosition() {savePosition(false);}
    private void savePosition(boolean firstOutput) {
        if(!prepared || temporary())return;
        int saved=progress.checkpoint(position(),ended);
        if(saved>=0 && PlaybackHistory.save(options,recordId,saved,ended,firstOutput) && listener!=null)
            listener.historyChanged(recordId);
    }

    void move(int direction) {
        if(rejectLocked() || !canMove(direction) || queue.move(direction)==null)return;
        savePosition();
        load(0);
    }

    private void finishTrack() {
        if(rejectLocked())return;
        // Empty streams can end without a decoder error. Never complete or advance them.
        if(!progress.started()) {
            fail(new PlaybackException("No playback output",null,PlaybackException.ERROR_CODE_UNSPECIFIED));
            return;
        }
        boolean advance=player.getPlayWhenReady() && !checkTimer();
        String next=advance && !privatePlayback && pointB<0?queue.afterEnd():null;
        if(advance && (pointB>=0 || id.equals(next))) {
            seek(pointB>=0?pointA:0);
            return;
        }
        ended=true;
        player.pause();
        boosting=false;
        savePosition();
        changed();
        if(next!=null)load(0);
        else {
            abandonFocus();
            leaveForeground();
        }
    }

    int pointA() {return pointA;}
    int pointB() {return pointB;}
    void clearLoop() {
        if(atB!=null)atB.cancel();
        atB=null;
        pointA=pointB=-1;
    }
    boolean startLoop() {
        int ms=framePosition();
        if(!prepared || ended || ms<0 || duration()-ms<500 || rejectLocked())return false;
        clearLoop();
        pointA=ms;
        changed();
        return true;
    }
    boolean endLoop() {
        return pointB<0 && setLoopEnd(framePosition());
    }
    boolean setLoopStart(int ms) {
        if(!prepared || ms<0 || duration()-ms<500 || (pointB>=0 && pointB-ms<500) || rejectLocked())return false;
        pointA=ms;
        if(pointB>=0)seek(pointA);else changed();
        return true;
    }
    boolean setLoopEnd(int ms) {
        if(!prepared || pointA<0 || ms<0 || ms>duration() || ms-pointA<500 || rejectLocked())return false;
        // Media time follows playback speed and buffering, including background playback.
        PlayerMessage message=player.createMessage((type,payload)->{
            if(payload==atB && playing() && position()>=pointB)seek(pointA);
        });
        message.setLooper(Looper.getMainLooper()).setPosition(ms).setPayload(message)
                .setDeleteAfterDelivery(false).send();
        if(atB!=null)atB.cancel();
        atB=message;
        pointB=ms;
        seek(pointA);
        return true;
    }

    long sleepRemaining() {return Math.max(0,sleepAt-SystemClock.elapsedRealtime());}
    void sleepTimer(int minutes) {
        main.removeCallbacks(sleep);
        sleepAt=minutes>0?SystemClock.elapsedRealtime()+minutes*60000L:0;
        if(sleepAt!=0)main.postDelayed(sleep,sleepRemaining());
        changed();
    }
    private boolean checkTimer() {
        if(sleepAt==0)return false;
        if(sleepRemaining()>0)return false;
        main.removeCallbacks(sleep);
        sleepAt=0;
        pause();
        leaveForeground();
        if(listener!=null)listener.timerExpired();
        return true;
    }

    void rememberAudio(Format format) {
        pendingAudio=null;
        if(!temporary())options.edit().putString("audio:track:"+id,AudioChoice.serialize(format)).apply();
    }

    int audioDelay() {return renderers==null?0:renderers.audioOffset.milliseconds;}

    void audioDelay(int milliseconds) {
        int delay=AudioOffset.normalize(milliseconds);
        if(renderers==null || delay==audioDelay())return;
        renderers.audioOffset=new AudioOffset.Request(delay);
        if(!temporary())options.edit().putInt("audio:sync:"+id,delay).apply();
        if(!prepared || ended || !hasAudio)return;
        if(frames!=null)frames.cancel();
        if(renderers.passthrough() && delay!=0) {
            // Re-select a PCM decoder when leaving an encoded output path.
            player.stop();
            player.prepare();
        } else if(player.isCurrentMediaItemSeekable()) {
            // Media3 can elide a seek to the same millisecond. Toggle adjacent
            // milliseconds to flush queued audio without cumulative drift.
            long now=player.getCurrentPosition();
            long adjacent=now^1L;
            if(duration()>0 && adjacent>=duration())adjacent=Math.max(0,now-1);
            if(frames!=null && adjacent!=now)frames.seeking();
            player.seekTo(adjacent);
        }
    }

    void subtitleDelay(int milliseconds) {
        if(renderers==null)return;
        long delay=milliseconds*1000L;
        if(renderers.delayUs==delay)return;
        renderers.delayUs=delay;
        // Re-read the active text sample after moving the subtitle clock backwards.
        if(prepared && !ended && player.getCurrentTracks().isTypeSelected(C.TRACK_TYPE_TEXT)) {
            if(frames!=null)frames.cancel();
            player.seekTo(player.getCurrentPosition());
        }
    }

    void play() {
        if(!prepared || rejectLocked() || checkTimer())return;
        if(frames!=null)frames.cancel();
        if(privatePlayback && (listener==null || !listener.screenVisible()))return;
        if(interrupted()) {
            // A second press while paused for a call cancels the pending restart.
            pause();
            Toast.makeText(this,"오디오 중단 후 자동 재개를 취소했습니다",Toast.LENGTH_SHORT).show();
            return;
        }
        if(background && hasAudio && !muted && !foreground)enterForeground();
        if(hasAudio && !muted && !requestFocus()) {
            Toast.makeText(this,"다른 앱에서 오디오를 사용 중입니다",Toast.LENGTH_SHORT).show();
            changed();
            return;
        }
        if(hasAudio && !muted)ensureSession();
        // A failed replay must not overwrite a previously confirmed completion.
        if(ended)progress.reset();
        if(pointB>=0 && (ended || position()>=pointB))seek(pointA);
        else if(ended)seek(0);
        player.play();
        if(!applySpeed(boosting?2f:speed)){boosting=false;speed=appliedSpeed;}
        changed();
    }
    void pause() {pause(false);}

    private void pause(boolean waitingForFocus) {
        if(rejectLocked())return;
        startWhenReady=false;
        boosting=false;
        if(playing())player.pause();
        savePosition();
        if(!waitingForFocus)abandonFocus();
        changed();
    }
    void seek(int value) {
        if(frames!=null)frames.cancel();
        seekFrame(value,value);
    }
    void seekFrame(int value,int displayedMs) {
        if(!prepared || rejectLocked())return;
        int target=Math.max(0,Math.min(value,duration()));
        if(pointB>=0 && (displayedMs<pointA || displayedMs>=pointB))clearLoop();
        if(!progress.started())startPosition=target;
        if(frames!=null && target!=position())frames.seeking();
        player.seekTo(target);
        ended=false;
        savePosition();
        changed();
    }
    void mute(boolean silent) {
        if(player==null || rejectLocked())return;
        muted=silent;
        if(muted) {
            abandonFocus();
            leaveForeground();
        } else if(hasAudio && playing()) {
            if(background)enterForeground();
            if(!requestFocus())pause();else ensureSession();
        }
        float level=muted?0:1;
        player.setVolume(level);
        changed();
    }
    void setSpeed(float value) {
        if(!prepared || rejectLocked() || !PlaybackSpeed.valid(value) || !applySpeed(value))return;
        boosting=false;
        speed=value;
        if(!temporary())options.edit().putFloat("speed:"+id,speed).apply();
        changed();
    }
    boolean boost(boolean enable) {
        if(rejectLocked())return false;
        if(enable==boosting)return true;
        if(enable && !playing())return false;
        if(playing() && !applySpeed(enable?2f:speed)) {
            if(!enable){boosting=false;speed=appliedSpeed;}
            return false;
        }
        boosting=enable;
        changed();
        return true;
    }
    private float setRate(float rate) {
        player.setPlaybackSpeed(rate);
        return player.getPlaybackParameters().speed;
    }

    private boolean applySpeed(float value) {
        if(value==appliedSpeed && player.getPlaybackParameters().speed==value)return true;
        if(!PlaybackSpeed.apply(appliedSpeed,value,this::setRate)) {
            unsupportedRate();
            return false;
        }
        previousSpeed=appliedSpeed;
        appliedSpeed=value;
        speedChangeAt=SystemClock.elapsedRealtime();
        checkpoint();
        return true;
    }

    private void restoreSpeed() {
        speedChangeAt=0;
        if(!PlaybackSpeed.apply(1f,previousSpeed,this::setRate))previousSpeed=1f;
        if(!boosting && !temporary() && options.contains("speed:"+id))
            options.edit().putFloat("speed:"+id,previousSpeed).apply();
        boosting=false;
        speed=appliedSpeed=previousSpeed;
        checkpoint();
        unsupportedRate();
        changed();
    }

    private void unsupportedRate() {
        Toast.makeText(this,"지원하지 않는 배속입니다. 이전 속도로 돌아갑니다.",Toast.LENGTH_SHORT).show();
    }

    boolean interrupted() {return interruption.pending();}

    private void focusChanged(int change) {
        if(!focused || rejectLocked())return;
        if(change<0) {
            boolean temporary=change==AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                    || change==AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK;
            // Keep the focus request and unplug receiver only while waiting for focus to return.
            pause(interruption.lost(temporary,options.getBoolean("resumeAfterInterruption",false),playing()));
        } else if(change==AudioManager.AUDIOFOCUS_GAIN) {
            interruption.gained();
            resumeIfFocused();
        }
    }

    void resumeIfFocused() {
        if(!interrupted() || rejectLocked())return;
        if(!options.getBoolean("resumeAfterInterruption",false)) {pause();return;}
        if(interruption.resume(prepared && !ended && (foreground || (listener!=null && listener.screenVisible()))))
            play();
    }

    private boolean requestFocus() {
        if(focused)return true;
        AudioManager manager=getSystemService(AudioManager.class);
        if(manager.requestAudioFocus(focus)!=AudioManager.AUDIOFOCUS_REQUEST_GRANTED)return false;
        focused=true;
        IntentFilter filter=new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
        if(Build.VERSION.SDK_INT>=33)registerReceiver(headphones,filter,RECEIVER_NOT_EXPORTED);
        else registerReceiver(headphones,filter);
        return true;
    }
    private void abandonFocus() {
        interruption.cancel();
        if(!focused)return;
        focused=false;
        getSystemService(AudioManager.class).abandonAudioFocusRequest(focus);
        unregisterReceiver(headphones);
    }
    // Android 13 exempts MediaStyle notifications linked to a live MediaSession
    // from POST_NOTIFICATIONS. No general notifications are sent by this app.
    @android.annotation.SuppressLint("NotificationPermission")
    private void changed() {
        if(locking || PrivacyGate.locked(this))return;
        if(listener!=null)listener.changed();
        if(session==null)return;
        boolean running=playing();
        long actions=PlaybackState.ACTION_PLAY_PAUSE|PlaybackState.ACTION_PLAY|PlaybackState.ACTION_PAUSE
                |PlaybackState.ACTION_SEEK_TO|PlaybackState.ACTION_STOP;
        if(canSkip(-1))actions|=PlaybackState.ACTION_SKIP_TO_PREVIOUS;
        if(canSkip(1))actions|=PlaybackState.ACTION_SKIP_TO_NEXT;
        session.setPlaybackState(new PlaybackState.Builder().setActions(actions)
                .addCustomAction(STOP,"재생 종료",R.drawable.stop)
                .setState(running?PlaybackState.STATE_PLAYING:PlaybackState.STATE_PAUSED,position(),running?appliedSpeed:0f)
                .build());
        if(foreground)getSystemService(NotificationManager.class).notify(NOTIFICATION,notification());
    }

    private boolean canSkip(int direction) {
        return prepared && !interrupted() && queue!=null && canMove(direction);
    }
    private void skip(int direction) {
        // A previously issued PendingIntent can outlive the last queue edit.
        if(!rejectLocked() && canSkip(direction) && (foreground || (listener!=null && listener.screenVisible())))move(direction);
    }

    private PendingIntent transport(String action) {
        Intent i=new Intent(this,PlaybackService.class).setAction(action).putExtra("transport",transportId);
        return PendingIntent.getService(this,Long.hashCode(transportId),i,PendingIntent.FLAG_IMMUTABLE);
    }
    private Notification.Action transportButton(int icon,String label,String action) {
        return new Notification.Action.Builder(icon,label,transport(action)).build();
    }

    private Notification notification() {
        boolean running=playing(),previous=canSkip(-1),next=canSkip(1);
        Notification.Builder card=new Notification.Builder(this,CHANNEL)
                .setSmallIcon(R.drawable.playback)
                .setContentTitle(mediaTitle()).setContentText(running?"재생 중":"일시 정지")
                .setContentIntent(session.getController().getSessionActivity())
                .setCategory(Notification.CATEGORY_TRANSPORT).setOnlyAlertOnce(true)
                .setShowWhen(false).setOngoing(running).setDeleteIntent(transport(STOP));
        if(previous)card.addAction(transportButton(android.R.drawable.ic_media_previous,"이전 영상",PREVIOUS));
        card.addAction(running?transportButton(android.R.drawable.ic_media_pause,"일시 정지",PAUSE)
                :transportButton(android.R.drawable.ic_media_play,"재생",PLAY));
        if(next)card.addAction(transportButton(android.R.drawable.ic_media_next,"다음 영상",NEXT));
        card.addAction(transportButton(R.drawable.stop,"재생 종료",STOP));
        Notification.MediaStyle style=new Notification.MediaStyle().setMediaSession(session.getSessionToken());
        if(previous || next)style.setShowActionsInCompactView(0,1,2);
        else style.setShowActionsInCompactView(0,1);
        return card.setStyle(style).build();
    }

    private String mediaTitle() {
        // Android may retain the last MediaSession title after the notification goes away.
        return PrivacyGate.enabled(this) || privatePlayback || !available(id)?"LumiPlayer":title;
    }
    private void updateMetadata() {
        session.setMetadata(new MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE,mediaTitle())
                .putLong(MediaMetadata.METADATA_KEY_DURATION,duration()).build());
    }
    // Headset transport works while the player is visible even when background
    // audio is disabled. Only an opted-in foreground service survives screen-off.
    private void ensureSession() {
        if(session!=null || privatePlayback)return;
        session=new MediaSession(this,"LumiPlayer");
        transportId=SystemClock.elapsedRealtimeNanos();
        MediaSession current=session;
        session.setSessionActivity(PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_IMMUTABLE));
        updateMetadata();
        session.setCallback(new MediaSession.Callback() {
            private boolean valid() {return current==session && !rejectLocked();}
            @Override public void onPlay() {
                if(valid() && (foreground || (listener!=null && listener.screenVisible())))play();
            }
            @Override public void onPause() {if(valid())pause();}
            @Override public void onStop() {if(valid())close(false);}
            @Override public void onSkipToPrevious() {if(valid())skip(-1);}
            @Override public void onSkipToNext() {if(valid())skip(1);}
            @Override public void onSeekTo(long pos) {if(valid())seek((int)Math.max(0,Math.min(duration(),pos)));}
            @Override public void onCustomAction(String action,android.os.Bundle extras) {
                if(valid() && STOP.equals(action))close(false);
            }
        });
        session.setActive(true);
    }

    private void enterForeground() {
        if(foreground || privatePlayback)return;
        NotificationChannel channel=new NotificationChannel(CHANNEL,"미디어 재생",NotificationManager.IMPORTANCE_LOW);
        channel.setSound(null,null);
        getSystemService(NotificationManager.class).createNotificationChannel(channel);
        ensureSession();
        try {
            // Start while the playback screen is visible, before background start restrictions apply.
            startForegroundService(new Intent(this,PlaybackService.class));
            if(Build.VERSION.SDK_INT>=29)startForeground(NOTIFICATION,notification(),ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            else startForeground(NOTIFICATION,notification());
            foreground=true;
            player.setWakeMode(C.WAKE_MODE_LOCAL);
        } catch(IllegalStateException | SecurityException e) {
            leaveForeground();
            Toast.makeText(this,"백그라운드 오디오 재생을 시작할 수 없습니다",Toast.LENGTH_SHORT).show();
        }
    }
    private void leaveForeground() {
        if(session==null)return;
        session.setCallback(null);
        session.setMetadata(null);
        session.setPlaybackState(null);
        session.setActive(false);
        session.release();
        session=null;
        transportId=0;
        if(!foreground)return;
        if(player!=null)player.setWakeMode(C.WAKE_MODE_NONE);
        foreground=false;
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }
    @Override public int onStartCommand(Intent intent,int flags,int startId) {
        String action=intent==null?null:intent.getAction();
        if(rejectLocked() || !foreground)stopSelf(startId);
        else if(intent==null || intent.getLongExtra("transport",0)!=transportId)return START_NOT_STICKY;
        else if(PLAY.equals(action))play();
        else if(PAUSE.equals(action))pause();
        else if(STOP.equals(action))close(false);
        else if(PREVIOUS.equals(action))skip(-1);
        else if(NEXT.equals(action))skip(1);
        return START_NOT_STICKY;
    }
    @Override public void onTaskRemoved(Intent rootIntent) {close(false);}
    private void close(boolean failed) {
        if(listener!=null)listener.close(failed);
        else release();
    }
    void release() {
        cancelLockTimer();
        if(frames!=null)frames.cancel();
        frames=null;
        info=null;
        savePosition();
        main.removeCallbacks(checkpoint);
        progress.reset();
        clearLoop();
        main.removeCallbacks(sleep);
        sleepAt=0;
        library=null;
        queue=null;
        startPosition=0;
        abandonFocus();
        leaveForeground();
        ExoPlayer old=player;
        player=null;
        id=recordId=title=pendingAudio=null;
        failure=null;
        privatePlayback=startWhenReady=background=muted=false;
        renderers=null;
        prepared=ended=hasAudio=false;
        boosting=skipFailures=false;
        speed=previousSpeed=appliedSpeed=1f;
        temporaryMarks.clear();
        if(old!=null)old.release();
    }
    @Override public void onDestroy() {
        listener=null;
        release();
        frameReader.shutdownNow();
        super.onDestroy();
    }
}
