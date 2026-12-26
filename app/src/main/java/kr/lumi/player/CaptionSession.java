package kr.lumi.player;

import android.content.ContentResolver;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.widget.Toast;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.Player;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.Tracks;
import androidx.media3.common.text.Cue;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.ui.CaptionStyleCompat;
import androidx.media3.ui.SubtitleView;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executor;

/** One caption layer per video, shared by the WebView and native controls. */
@androidx.annotation.OptIn(markerClass=androidx.media3.common.util.UnstableApi.class)
final class CaptionSession implements Player.Listener {
    static final int[] COLORS={Color.WHITE,0xffffdf62,0xff74ecff,0xff85f5b2,0xffffaccc};
    static final String[] COLOR_NAMES={"흰색","노랑","하늘색","연두","분홍"};
    static final String[] EDGES={"없음","외곽선","그림자"};
    final MainActivity owner;
    final SubtitleView view;
    final ExoPlayer player;
    private final PlaybackService service;
    private final SharedPreferences prefs;
    private final Executor worker;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final Runnable tick=this::render;
    private final String syncKey;
    private CaptionMenu menu;
    private CaptionFile file;
    private boolean useFile,closed;
    private int request;
    private List<Cue> last;
    int size,color,edge,position,delay;

    CaptionSession(MainActivity owner,PlaybackService service,String id,SharedPreferences prefs,Executor worker) {
        this.owner=owner;
        this.service=service;
        this.prefs=prefs;
        this.worker=worker;
        player=service.output();
        syncKey="caption:sync:"+id;
        size=prefs.getInt("caption:size",20);
        color=prefs.getInt("caption:color",0);
        edge=prefs.getInt("caption:edge",1);
        position=prefs.getInt("caption:position",8);
        delay=prefs.getInt(syncKey,0);
        service.subtitleDelay(delay);
        view=new SubtitleView(owner);
        view.setApplyEmbeddedFontSizes(false);
        view.setApplyEmbeddedStyles(false);
        style();
        player.addListener(this);
        render();
    }

    void open() {
        if(closed || menu!=null)return;
        menu=new CaptionMenu(this);
        menu.show(()->menu=null);
    }
    void close() {
        closed=true;
        player.removeListener(this);
        handler.removeCallbacksAndMessages(null);
        if(menu!=null)menu.dismiss();
    }

    void autoLoad(VideoLibrary.Target video) {load(video,null);}
    void selected(Uri uri) {load(null,uri);}
    private void load(VideoLibrary.Target video,Uri uri) {
        final int token=++request;
        ContentResolver resolver=owner.getContentResolver();
        worker.execute(()->{
            try {
                CaptionFile result=uri==null?CaptionFile.sibling(resolver,video):CaptionFile.selected(resolver,uri);
                if(result==null)return;
                handler.post(()->{
                    if(closed || token!=request)return;
                    file=result;
                    select(C.TRACK_TYPE_TEXT,new Choice(file.name,null,0,true));
                    if(menu!=null)menu.refresh();
                    if(uri!=null)Toast.makeText(owner,"자막을 불러왔습니다",Toast.LENGTH_SHORT).show();
                });
            } catch(IOException | RuntimeException error) {
                if(uri!=null)handler.post(()->{
                    if(closed || token!=request)return;
                    String message=error instanceof IOException && !(error instanceof java.io.FileNotFoundException)
                            ?error.getMessage():null;
                    Toast.makeText(owner,message!=null && message.startsWith("자막")
                            ?message:"자막을 읽을 수 없습니다. SRT, SMI, ASS 파일을 확인해 주세요.",Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    @Override public void onEvents(Player source,Player.Events events) {
        if(closed)return;
        if(events.contains(Player.EVENT_TRACKS_CHANGED) && menu!=null)menu.refresh();
        render();
    }

    private void render() {
        handler.removeCallbacks(tick);
        if(closed)return;
        List<Cue> cues=Collections.emptyList();
        if(!service.ended()) {
            if(useFile) {
                long time=(player.getCurrentPosition()-delay)*1000L;
                cues=file.timeline.getCues(time);
                if(player.isPlaying()) {
                    int next=file.timeline.getNextEventTimeIndex(time);
                    if(next>=0) {
                        long gap=file.timeline.getEventTime(next)-time;
                        long wait=(long)(gap/(1000*player.getPlaybackParameters().speed));
                        handler.postDelayed(tick,Math.max(12,Math.min(500,wait)));
                    }
                }
            } else if(!disabled())cues=player.getCurrentCues().cues;
        }
        if(cues==last)return;
        last=cues;
        // Keep bitmap tracks intact. Stack simultaneous dialogue at the user's chosen position.
        List<Cue> shown=new ArrayList<>();
        StringBuilder lines=new StringBuilder();
        for(Cue cue:cues) {
            if(cue.bitmap!=null)shown.add(cue);
            else if(cue.text!=null && cue.text.length()>0) {
                if(lines.length()>0)lines.append('\n');
                lines.append(cue.text);
            }
        }
        if(lines.length()>0)shown.add(new Cue.Builder().setText(lines.toString()).build());
        view.setCues(shown);
    }

    void changeDelay(int ms) {
        delay=Math.max(-30000,Math.min(30000,ms));
        if(!syncKey.startsWith("caption:sync:once_"))prefs.edit().putInt(syncKey,delay).apply();
        if(!useFile)service.subtitleDelay(delay);
        render();
    }

    void saveStyle() {
        prefs.edit().putInt("caption:size",size).putInt("caption:color",color)
                .putInt("caption:edge",edge).putInt("caption:position",position).apply();
        style();
    }

    CaptionStyleCompat captionStyle() {
        int type=edge==1?CaptionStyleCompat.EDGE_TYPE_OUTLINE:edge==2?
                CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW:CaptionStyleCompat.EDGE_TYPE_NONE;
        return new CaptionStyleCompat(COLORS[color],Color.TRANSPARENT,Color.TRANSPARENT,type,Color.BLACK,null);
    }
    void style() {
        view.setStyle(captionStyle());
        view.setFixedTextSize(TypedValue.COMPLEX_UNIT_SP,owner.isInPictureInPictureMode()?Math.min(size,12):size);
        view.setBottomPaddingFraction(position/100f);
    }

    private boolean disabled() {
        return player.getTrackSelectionParameters().disabledTrackTypes.contains(C.TRACK_TYPE_TEXT);
    }

    static final class Choice {
        final String title;
        final Tracks.Group group;
        final int index;
        final boolean selected;
        Choice(String title,Tracks.Group group,int index,boolean selected) {
            this.title=title;this.group=group;this.index=index;this.selected=selected;
        }
        boolean supported() {return group==null || group.isTrackSupported(index);}
    }

    List<Choice> choices(int type) {
        List<Choice> items=new ArrayList<>();
        boolean text=type==C.TRACK_TYPE_TEXT;
        if(text) {
            items.add(new Choice("자막 끄기",null,-1,!useFile && (disabled() || !player.getCurrentTracks().isTypeSelected(type))));
            if(file!=null)items.add(new Choice(file.name,null,0,useFile));
        }
        int count=0;
        for(Tracks.Group group:player.getCurrentTracks().getGroups()) {
            if(group.getType()!=type)continue;
            for(int i=0;i<group.length;i++) {
                Format f=group.getTrackFormat(i);
                String language=f.language==null || "und".equals(f.language)?"":Locale.forLanguageTag(f.language)
                        .getDisplayLanguage(Locale.KOREAN);
                String label=(text?"내장 자막 ":"오디오 ")+(++count);
                if(!language.isEmpty())label+=" · "+language;
                if(f.label!=null && !f.label.equals(language))label+=" · "+f.label;
                if(!text && f.channelCount>0)label+=" · "+f.channelCount+"채널";
                if(!group.isTrackSupported(i))label+=" (지원 안 됨)";
                items.add(new Choice(label,group,i,group.isTrackSelected(i) && (!text || !useFile && !disabled())));
            }
        }
        return items;
    }

    void select(int type,Choice item) {
        if(closed || !item.supported())return;
        if(type==C.TRACK_TYPE_TEXT) {
            request++; // A slow automatic lookup must never override a manual choice.
            useFile=item.group==null && item.index==0;
            if(item.group!=null)service.subtitleDelay(delay);
        }
        TrackSelectionParameters.Builder builder=player.getTrackSelectionParameters().buildUpon()
                .clearOverridesOfType(type).setTrackTypeDisabled(type,item.group==null);
        if(item.group!=null)builder.setOverrideForType(new TrackSelectionOverride(item.group.getMediaTrackGroup(),item.index));
        player.setTrackSelectionParameters(builder.build());
        render();
    }
}
