package kr.lumi.player;

import android.content.Intent;
import android.content.SharedPreferences;

import java.util.HashSet;
import java.util.Set;

import static kr.lumi.player.CaptionPolicy.*;

final class CaptionPolicyChecks {
    private static final int READ=Intent.FLAG_GRANT_READ_URI_PERMISSION;
    private static final int FLAGS=READ|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION;
    private static final String URI="content://example/document/1";
    private static final String NAME="여행.en.srt";

    private static class Grants implements CaptionLinks.Access {
        final Set<String> held=new HashSet<>();
        int takes,releases;
        boolean reject;
        public boolean held(String uri) {return held.contains(uri);}
        public void take(String uri) {
            takes++;
            if(reject)throw new SecurityException();
            held.add(uri);
        }
        public void release(String uri) {
            if(!held.remove(uri))throw new AssertionError("double release");
            releases++;
        }
    }

    private static String best(String manual,String lang) {
        String winner=OFF;
        int score=SKIP;
        for(String file:new String[]{"여행2.ko.srt","여행2.en.srt","여행.smi","여행.ko.srt",NAME}) {
            String tag=CaptionText.language("여행.mkv",file);
            if(tag==null)continue;
            int rank=rank(manual,lang,"file:"+file,tag,false);
            if(rank<score) {score=rank;winner="file:"+file;}
        }
        int embedded=rank(manual,lang,"track:1","ja",true);
        return embedded<score?"track:1":winner;
    }

    public static void main(String[] args) {
        HistoryChecks storage=new HistoryChecks();
        SharedPreferences prefs=storage.preferences();
        CaptionLinks a=new CaptionLinks(prefs,"one"),b=new CaptionLinks(prefs,"two");
        assert best(a.choice(),"ko").equals("file:여행.ko.srt");
        assert best(AUTO,"eng").equals("file:"+NAME);
        assert best(AUTO,"ja-JP").equals("track:1");
        assert best(AUTO,"fr").equals("file:여행.smi");
        assert rank(AUTO,"it","track:1","ita",false)<rank(AUTO,"it","file:여행.smi","",false);
        assert rank(AUTO,"","track:1","ja",true)<SKIP;
        assert rank(AUTO,"ko","track:2","ja",false)==SKIP;
        assert rank(AUTO,"ko","track:2","kor",false)<rank(AUTO,"ko","file:여행.smi","",false);
        a.select("file:"+NAME);
        assert best(new CaptionLinks(storage.preferences(),"one").choice(),"ko").equals("file:"+NAME);
        a.select("track:1");
        assert best(new CaptionLinks(storage.preferences(),"one").choice(),"en").equals("track:1");
        a.select(OFF);
        assert best(new CaptionLinks(storage.preferences(),"one").choice(),"en").equals(OFF);
        assert b.choice().equals(AUTO);
        Grants grants=new Grants();
        assert !a.remember(grants,URI,NAME,false,FLAGS);
        assert !a.remember(grants,URI,NAME,true,READ);
        assert !new CaptionLinks(prefs,"once_123").remember(grants,URI,NAME,true,FLAGS);
        assert grants.takes==0 && a.uri()==null;
        grants.reject=true;
        assert !a.remember(grants,URI,NAME,true,FLAGS);
        assert a.uri()==null && a.choice().equals(OFF);
        grants.reject=false;
        assert a.remember(grants,URI,NAME,true,FLAGS);
        assert b.remember(grants,URI,NAME,true,FLAGS);
        assert grants.takes==2 && a.choice().equals(LINKED);
        a.select(OFF);
        assert a.uri().equals(URI);
        a.unlink(grants);
        assert grants.held(URI) && a.choice().equals(OFF);
        assert b.choice().equals(LINKED) && b.name().equals(NAME);
        b.unlink(grants);
        assert !grants.held(URI) && grants.releases==1 && b.choice().equals(AUTO);

        // A grant that predates caption linking belongs to another feature.
        grants.held.add(URI);
        assert b.remember(grants,URI,NAME,true,FLAGS);
        b.unlink(grants);
        assert grants.held(URI) && grants.releases==1;
        grants.held.clear();
        assert b.remember(grants,URI,NAME,true,FLAGS);
        grants.held.clear();
        b.unlink(grants);
        assert new CaptionLinks(storage.preferences(),"two").uri()==null;
        assert b.choice().equals(AUTO);
        System.out.println("Caption ranking, per-video selection, one-time grants, sharing and revocation passed.");
        if(args.length==0 || !args[0].equals("--json"))return;
        assert b.remember(grants,URI,NAME,true,FLAGS);
        prefs.edit().putInt("caption:sync:two",-600).putInt("audio:sync:two",300)
                .putString("audio:track:two","en-stereo").apply();
        VideoState.move(prefs,"two","new");
        CaptionLinks moved=new CaptionLinks(prefs,"new");
        assert b.uri()==null && moved.uri().equals(URI) && moved.choice().equals(LINKED);
        assert prefs.getInt("audio:sync:new",0)==300 && prefs.getInt("caption:sync:new",0)==-600;
        assert prefs.getString("audio:track:new","").equals("en-stereo");
        assert CaptionLinks.prune(prefs,grants).contains(URI);
        VideoState.move(prefs,"new","");
        assert CaptionLinks.prune(prefs,grants).isEmpty();
        assert !grants.held(URI) && !prefs.contains("audio:sync:new") && !prefs.contains("audio:track:new");
        System.out.println("Track identities, independent sync and caption grants follow file edits.");
    }
}
