package kr.lumi.player;

import android.content.ContentResolver;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.Player;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.Tracks;
import androidx.media3.common.text.Cue;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.ui.SubtitleView;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.List;
import org.json.JSONArray;
import java.util.Locale;
import java.util.concurrent.Executor;

/** One caption layer per video, shared by the WebView and native controls. */
@androidx.annotation.OptIn(markerClass=androidx.media3.common.util.UnstableApi.class)
final class CaptionSession implements Player.Listener {
    final CaptionAppearance appearance;
    private final CaptionLinks links;
    private final CaptionLinks.Access access;
    private final ContentResolver resolver;
    private final Set<String> failed=new HashSet<>();
    private List<CaptionFile.Match> siblings=Collections.emptyList();
    private String active=CaptionPolicy.OFF;
    private boolean scanned,restore=true;
    private CaptionFile temporary;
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
    private List<Cue> displayed=Collections.emptyList();
    int delay;

    CaptionSession(MainActivity owner,PlaybackService service,String id,SharedPreferences prefs,Executor worker) {
        this.owner=owner;
        this.service=service;
        this.prefs=prefs;
        this.worker=worker;
        player=service.output();
        syncKey="caption:sync:"+id;
        appearance=new CaptionAppearance(prefs);
        links=new CaptionLinks(prefs,service.privatePlayback()?"once_private":id);
        resolver=owner.getContentResolver();
        access=CaptionLinks.access(resolver);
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

    void autoLoad(VideoLibrary.Target video) {
        if(CaptionPolicy.OFF.equals(links.choice()))apply(null,null);
        if(!canRemember()) {
            scanned=true;
            resolve();
            return;
        }
        worker.execute(()->{
            List<CaptionFile.Match> files;
            try {files=CaptionFile.siblings(resolver,video);}
            catch(RuntimeException unavailable) {files=Collections.emptyList();}
            List<CaptionFile.Match> discovered=files;
            handler.post(()->{
                if(closed)return;
                siblings=discovered;
                scanned=true;
                resolve();
                refresh();
            });
        });
    }

    String preferredLanguage() {return prefs.getString("caption:language","ko");}
    void preferredLanguage(String tag) {
        prefs.edit().putString("caption:language",tag).apply();
        if(CaptionPolicy.AUTO.equals(links.choice()) && !CaptionPolicy.TEMP.equals(active))automatic();
    }
    boolean canRemember() {return links.persistent();}
    boolean linked() {return links.uri()!=null;}
    void unlink() {
        boolean reset=CaptionPolicy.LINKED.equals(active) || CaptionPolicy.LINKED.equals(links.choice());
        links.unlink(access);
        if(reset || restore)automatic();
        refresh();
    }
    int audioDelay() {return service.audioDelay();}
    void changeAudioDelay(int ms) {service.audioDelay(ms);}

    private void automatic() {
        request++;
        failed.clear();
        restore=true;
        resolve();
    }

    // Resolve only when both embedded tracks and readable neighbours are known.
    // Repeated track callbacks must not undo an explicit selection.
    private void resolve() {
        if(!restore || closed || !scanned)return;
        if(player.getCurrentTracks().getGroups().isEmpty() && player.getPlaybackState()!=Player.STATE_READY)return;
        restore=false;
        String manual=links.choice(),preferred=preferredLanguage();
        int rank=CaptionPolicy.SKIP;
        Choice best=null;
        for(Choice item:choices(C.TRACK_TYPE_TEXT)) {
            if(!item.supported() || failed.contains(item.key))continue;
            int score=CaptionPolicy.rank(manual,preferred,item.key,item.language,item.isDefault);
            if(score<rank) {best=item;rank=score;}
        }
        if(best!=null && best.group==null)loadChoice(best,true);
        else apply(best,null);
    }

    private void refresh() {if(menu!=null)menu.refresh();}
    private void notice(String message) {Toast.makeText(owner,message,Toast.LENGTH_LONG).show();}

    void selected(Uri uri,boolean remember,int flags) {
        if(closed)return;
        restore=false;
        final int token=++request;
        worker.execute(()->{
            try {
                CaptionFile result=CaptionFile.selected(resolver,uri);
                handler.post(()->{
                    if(closed || token!=request)return;
                    boolean saved=links.remember(access,uri.toString(),result.name,remember,flags);
                    temporary=saved?null:result;
                    applyFile(saved?CaptionPolicy.LINKED:CaptionPolicy.TEMP,result);
                    String message=saved?"자막 연결을 기억합니다.":remember?
                            "지속 읽기 권한이 없어 이번 재생에만 적용합니다.":"이번 재생에만 자막을 적용합니다.";
                    notice(message+(result.warning==null?"":" "+result.warning));
                });
            } catch(IOException | RuntimeException error) {
                handler.post(()->{
                    if(closed || token!=request)return;
                    notice(failureMessage(error));
                });
            }
        });
    }

    private static String failureMessage(Exception error) {
        if(error instanceof IOException && !(error instanceof java.io.FileNotFoundException)
                && error.getMessage()!=null && error.getMessage().matches("^(자막|표시할|파일|SRT).*"))
            return error.getMessage();
        return "자막을 읽을 수 없습니다. SRT, SMI, ASS, VTT, SSA 파일을 확인해 주세요.";
    }

    private void loadChoice(Choice item,boolean automatic) {
        final int token=++request;
        String link=links.uri();
        boolean linked=CaptionPolicy.LINKED.equals(item.key);
        worker.execute(()->{
            try {
                CaptionFile result;
                if(linked) {
                    if(link==null || !access.held(link))throw new SecurityException();
                    result=CaptionFile.selected(resolver,Uri.parse(link));
                } else result=item.match.read(resolver);
                handler.post(()->{
                    if(closed || token!=request || (linked && !java.util.Objects.equals(link,links.uri())))return;
                    if(!automatic)links.select(item.key);
                    applyFile(item.key,result);
                    if(result.warning!=null)notice(result.warning);
                });
            } catch(IOException | RuntimeException error) {
                handler.post(()->{
                    if(closed || token!=request || (linked && !java.util.Objects.equals(link,links.uri())))return;
                    if(linked && (error instanceof SecurityException || error instanceof java.io.FileNotFoundException)) {
                        links.unlink(access);
                        notice("연결한 자막에 접근할 수 없습니다. CC에서 파일을 다시 선택해 주세요.");
                    } else if(!automatic || linked || item.key.equals(links.choice()))notice(failureMessage(error));
                    if(automatic) {
                        failed.add(item.key);
                        restore=true;
                        resolve();
                    }
                    refresh();
                });
            }
        });
    }

    @Override public void onEvents(Player source,Player.Events events) {
        if(closed)return;
        if(events.contains(Player.EVENT_TRACKS_CHANGED) || events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED)) {
            resolve();
            refresh();
        }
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
            } else if(!CaptionPolicy.OFF.equals(active) && !disabled())cues=player.getCurrentCues().cues;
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
        displayed=shown;
        view.setCues(shown);
    }

    boolean showing() {return !displayed.isEmpty();}

    // Re-layout only the displayed cues on the visible video, without the
    // player's bottom inset. In portrait the live captions may be in a letterbox.
    void drawScene(android.graphics.Bitmap frame,SceneBounds bounds) {
        if(!showing())return;
        SceneImage.drawCaptions(owner,frame,bounds,appearance,displayed);
    }

    void changeDelay(int ms) {
        delay=Math.max(-30000,Math.min(30000,ms));
        if(canRemember())prefs.edit().putInt(syncKey,delay).apply();
        if(!useFile)service.subtitleDelay(delay);
        render();
    }

    void style() {appearance.apply(view,owner.isInPictureInPictureMode());}

    boolean imageTrack() {
        if(useFile || disabled() || CaptionPolicy.OFF.equals(active))return false;
        for(Tracks.Group group:player.getCurrentTracks().getGroups()) {
            if(group.getType()!=C.TRACK_TYPE_TEXT)continue;
            for(int i=0;i<group.length;i++)if(group.isTrackSelected(i)) {
                String mime=group.getTrackFormat(i).sampleMimeType;
                if("application/pgs".equals(mime) || "application/vobsub".equals(mime)
                        || "application/dvbsubs".equals(mime))return true;
            }
        }
        for(Cue cue:player.getCurrentCues().cues)if(cue.bitmap!=null)return true;
        return false;
    }

    private boolean disabled() {
        return player.getTrackSelectionParameters().disabledTrackTypes.contains(C.TRACK_TYPE_TEXT);
    }

    static final class Choice {
        final String title,key,language;
        final Tracks.Group group;
        final int index;
        final boolean selected,isDefault;
        final CaptionFile.Match match;

        Choice(String title,String key,boolean selected,CaptionFile.Match match) {
            this.title=title;this.key=key;this.selected=selected;this.match=match;
            group=null;index=-1;language=match==null?"":match.language;isDefault=false;
        }
        Choice(String title,String key,Tracks.Group group,int index,boolean selected) {
            this.title=title;this.key=key;this.group=group;this.index=index;this.selected=selected;match=null;
            Format format=group.getTrackFormat(index);
            language=format.language;
            isDefault=(format.selectionFlags & C.SELECTION_FLAG_DEFAULT)!=0;
        }
        boolean supported() {return group==null || group.isTrackSupported(index);}
    }

    List<Choice> choices(int type) {
        List<Choice> items=new ArrayList<>();
        boolean text=type==C.TRACK_TYPE_TEXT;
        if(text) {
            items.add(new Choice("자동 선택",CaptionPolicy.AUTO,false,null));
            items.add(new Choice("자막 끄기",CaptionPolicy.OFF,CaptionPolicy.OFF.equals(active),null));
            if(linked())items.add(new Choice("연결한 자막 · "+links.name(),CaptionPolicy.LINKED,
                    CaptionPolicy.LINKED.equals(active),null));
            if(temporary!=null)items.add(new Choice(temporary.name+" · 이번 재생",CaptionPolicy.TEMP,
                    CaptionPolicy.TEMP.equals(active),null));
            for(CaptionFile.Match match:siblings) {
                if(match.uri.toString().equals(links.uri()) && CaptionPolicy.LINKED.equals(links.choice()))continue;
                String key="file:"+match.name;
                items.add(new Choice(match.name,key,key.equals(active),match));
            }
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
                String key="track:"+new JSONArray().put(f.language).put(f.label).put(f.sampleMimeType)
                        .put(f.id==null?Integer.toString(count):f.id).toString();
                items.add(new Choice(label,key,group,i,group.isTrackSelected(i) && (!text || !useFile && !disabled())));
            }
        }
        return items;
    }

    void select(int type,Choice item) {
        if(closed || !item.supported())return;
        if(type==C.TRACK_TYPE_AUDIO) {
            service.rememberAudio(item.group.getTrackFormat(item.index));
            override(type,item);
            return;
        }
        request++;
        restore=false;
        if(CaptionPolicy.AUTO.equals(item.key)) {
            links.select(CaptionPolicy.AUTO);
            automatic();
        } else if(CaptionPolicy.TEMP.equals(item.key))applyFile(item.key,temporary);
        else if(item.match!=null || CaptionPolicy.LINKED.equals(item.key))loadChoice(item,false);
        else {
            links.select(item.key);
            apply(item,null);
        }
    }

    private void applyFile(String key,CaptionFile result) {
        apply(new Choice(result.name,key,true,null),result);
    }

    private void apply(Choice item,CaptionFile result) {
        active=item==null?CaptionPolicy.OFF:item.key;
        useFile=result!=null;
        file=result;
        if(item!=null && item.group!=null)service.subtitleDelay(delay);
        override(C.TRACK_TYPE_TEXT,item);
        last=null;
        render();
        refresh();
    }

    private void override(int type,Choice item) {
        boolean embedded=item!=null && item.group!=null;
        TrackSelectionParameters.Builder builder=player.getTrackSelectionParameters().buildUpon()
                .clearOverridesOfType(type).setTrackTypeDisabled(type,!embedded);
        if(embedded)builder.setOverrideForType(new TrackSelectionOverride(item.group.getMediaTrackGroup(),item.index));
        player.setTrackSelectionParameters(builder.build());
    }
}
