package kr.lumi.player;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static kr.lumi.player.Backup.integer;
import static kr.lumi.player.Backup.require;

/** Only global presentation and playback preferences are portable. No paths, file overrides,
 * hidden-folder visibility, authentication, storage permissions or retention settings. */
final class BackupSettings {
    private BackupSettings() {}

    private static final List<String> KEYS=Arrays.asList(
            "theme","autoNext","autoResume","backgroundAudio","resumeAfterInterruption","hideDelay",
            "tapAction","doubleAction","holdAction","seekSeconds","defaultSpeed","autoPip",
            "caption:size","caption:color","caption:edge","caption:position","caption:font",
            "caption:transparency","caption:language","sort","ascending",
            "list","flat","display","showBanner","playerShortcuts");
    private static final List<String> WEB_ONLY=Arrays.asList("list","flat","display","showBanner","playerShortcuts");
    private static final List<String> DISPLAY=Arrays.asList("thumb","length","extension","modified",
            "size","seen","resolution","fps","path","status","overlay","columns","thumbSize","spacing","nameLines");
    private static final List<String> BUTTONS=Arrays.asList("previous-video","next-video","lock","mute",
            "speed","options","fullscreen","pip","captions","aspect","rotation","heart");

    static JSONObject collect(SharedPreferences options,JSONObject web) throws JSONException {
        Map<String,?> nativeValues=options.getAll();
        JSONObject prefs=web.optJSONObject("preferences");
        JSONObject result=new JSONObject();
        for(String key:KEYS) {
            Object value=WEB_ONLY.contains(key)?null:nativeValues.get(key);
            // The web and fallback lists have independent ordering preferences.
            if(prefs!=null && !key.startsWith("caption:") && prefs.has(key)
                    && (value==null || key.equals("sort") || key.equals("ascending")))value=prefs.opt(key);
            if(value==null)continue;
            try {
                if(key.equals("display") && value instanceof JSONObject display)value=display(display,false);
                result.put(key,validate(key,value));
            } catch(IllegalArgumentException invalid) { /* Ignore obsolete local values. */ }
        }
        return result;
    }

    static void preview(SharedPreferences options,JSONObject web,JSONObject data,Backup.Plan plan) throws JSONException {
        JSONObject prefs=web.optJSONObject("preferences");
        if(prefs==null)prefs=new JSONObject();
        JSONObject overlay=plan.web.getJSONObject("preferences");
        Map<String,?> nativeValues=options.getAll();
        for(Iterator<String> keys=data.keys();keys.hasNext();) {
            String key=keys.next();
            require(KEYS.contains(key));
            Object value=validate(key,data.get(key));
            boolean changed=false;
            if(!WEB_ONLY.contains(key) && !value.equals(nativeValues.get(key))) {
                plan.stage(key,value);
                changed=true;
            }
            if(!key.startsWith("caption:")) {
                Object old=prefs.opt(key);
                if(value instanceof JSONObject fields && old instanceof JSONObject current) {
                    JSONObject merged=display(current,false);
                    boolean changedField=false;
                    for(Iterator<String> names=fields.keys();names.hasNext();) {
                        String name=names.next();
                        if(!fields.get(name).equals(merged.opt(name)))changedField=true;
                        merged.put(name,fields.get(name));
                    }
                    if(changedField) {
                        overlay.put(key,merged);
                        changed=true;
                    }
                } else if(!sameValue(value,old)) {
                    overlay.put(key,value);
                    changed=true;
                }
            }
            if(changed)plan.added++;
            else plan.duplicates++;
        }
    }

    private static boolean sameValue(Object value,Object old) {
        if(value instanceof Number n && old instanceof Number m)return n.doubleValue()==m.doubleValue();
        if(value instanceof JSONArray && old instanceof JSONArray)return value.toString().equals(old.toString());
        return value.equals(old);
    }

    private static Object validate(String key,Object value) throws JSONException {
        switch(key) {
            case "theme": return (int)integer(value,0,3);
            case "sort": return (int)integer(value,0,9);
            case "hideDelay": require(Arrays.asList(0,2,3,5,10).contains(value));break;
            case "tapAction": require(Controls.Gesture.TAP.accepts(value));break;
            case "doubleAction": require(Controls.Gesture.DOUBLE.accepts(value));break;
            case "holdAction": require(Controls.Gesture.HOLD.accepts(value));break;
            case "seekSeconds": require(Arrays.asList(5,10,15,30,60).contains(value));break;
            case "defaultSpeed": {
                require(value instanceof Number);
                double rate=((Number)value).doubleValue();
                require(rate>=.25 && rate<=4 && 4*rate==(int)(4*rate));
                return (float)rate;
            }
            case "caption:size": return (int)integer(value,12,36);
            case "caption:color": return (int)integer(value,0,4);
            case "caption:edge": return (int)integer(value,0,2);
            case "caption:position": return (int)integer(value,2,80);
            case "caption:font": return (int)integer(value,0,3);
            case "caption:transparency": return (int)integer(value,0,100);
            case "caption:language": require(value instanceof String tag && (tag.isEmpty() || tag.matches("[a-z]{2}")));break;
            case "display": {
                require(value instanceof JSONObject);
                return display((JSONObject)value,true);
            }
            case "playerShortcuts": {
                require(value instanceof JSONArray);
                JSONArray buttons=(JSONArray)value;
                require(buttons.length()<=4);
                Set<Object> unique=new HashSet<>();
                for(int i=0;i<buttons.length();i++) {
                    Object button=buttons.get(i);
                    require(BUTTONS.contains(button) && unique.add(button));
                }
                break;
            }
            default: require(value instanceof Boolean);
        }
        return value;
    }

    private static JSONObject display(JSONObject fields,boolean strict) throws JSONException {
        JSONObject safe=new JSONObject();
        for(String key:DISPLAY) {
            if(!fields.has(key))continue;
            Object value=fields.get(key);
            boolean valid=switch(key) {
                case "columns" -> Arrays.asList(0,2,3,4,5).contains(value);
                case "nameLines" -> Arrays.asList(0,1,2).contains(value);
                case "thumbSize" -> Arrays.asList("small","normal","large").contains(value);
                case "spacing" -> Arrays.asList("tight","normal","wide").contains(value);
                default -> value instanceof Boolean;
            };
            if(valid)safe.put(key,value);
        }
        if(strict)require(safe.length()==fields.length());
        return safe;
    }
}
