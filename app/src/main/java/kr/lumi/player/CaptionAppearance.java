package kr.lumi.player;

import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.util.TypedValue;

import androidx.media3.ui.CaptionStyleCompat;
import androidx.media3.ui.SubtitleView;

/** Text captions and their live preview use the same defaults and renderer. */
@androidx.annotation.OptIn(markerClass=androidx.media3.common.util.UnstableApi.class)
final class CaptionAppearance {
    static final int[] COLORS={Color.WHITE,0xffffdf62,0xff74ecff,0xff85f5b2,0xffffaccc};
    static final String[] COLOR_NAMES={"흰색","노랑","하늘색","연두","분홍"};
    static final String[] EDGES={"없음","외곽선","그림자"};
    static final String[] FONTS={"기본","굵은 글꼴","명조체","고정폭"};
    private final SharedPreferences prefs;
    int size,color,edge,position,font,transparency;

    CaptionAppearance(SharedPreferences prefs) {
        this.prefs=prefs;
        reset();
        size=read("size",size,12,36);
        color=read("color",color,0,COLORS.length-1);
        edge=read("edge",edge,0,EDGES.length-1);
        position=read("position",position,2,80);
        font=read("font",font,0,FONTS.length-1);
        transparency=read("transparency",transparency,0,100);
    }

    private int read(String key,int fallback,int min,int max) {
        int value=prefs.getInt("caption:"+key,fallback);
        return value<min || value>max?fallback:value;
    }

    void reset() {
        size=20;
        color=0;
        edge=1;
        position=8;
        font=0;
        transparency=100;
    }

    void save() {
        prefs.edit().putInt("caption:size",size).putInt("caption:color",color)
                .putInt("caption:edge",edge).putInt("caption:position",position)
                .putInt("caption:font",font).putInt("caption:transparency",transparency).apply();
    }

    CaptionStyleCompat style() {
        int type=edge==1?CaptionStyleCompat.EDGE_TYPE_OUTLINE:edge==2?
                CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW:CaptionStyleCompat.EDGE_TYPE_NONE;
        Typeface face=switch(font) {
            case 1 -> Typeface.DEFAULT_BOLD;
            case 2 -> Typeface.SERIF;
            case 3 -> Typeface.MONOSPACE;
            default -> Typeface.DEFAULT;
        };
        int background=Math.round(255*(100-transparency)/100f)<<24;
        return new CaptionStyleCompat(COLORS[color],background,Color.TRANSPARENT,type,Color.BLACK,face);
    }

    void apply(SubtitleView view,boolean pip) {
        view.setStyle(style());
        view.setFixedTextSize(TypedValue.COMPLEX_UNIT_SP,pip?Math.min(size,12):size);
        view.setBottomPaddingFraction(position/100f);
    }
}
