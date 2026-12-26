package kr.lumi.player;

/** Lower ranks win. The picker order breaks ties between equivalent formats or tracks. */
final class CaptionPolicy {
    static final String AUTO="auto", OFF="off", LINKED="linked", TEMP="temporary";
    static final int SKIP=Integer.MAX_VALUE;

    private CaptionPolicy() {}

    static int rank(String manual,String preferred,String key,String lang,boolean isDefault) {
        if(OFF.equals(manual))return SKIP;
        if(!AUTO.equals(manual) && key.equals(manual))return 0;
        boolean file=key.startsWith("file:");
        if(!file && !key.startsWith("track:"))return SKIP;
        String target=CaptionText.baseLanguage(preferred);
        if(!target.isEmpty() && target.equals(CaptionText.baseLanguage(lang)))return file?1:isDefault?2:3;
        if(file)return lang.isEmpty()?4:5;
        return isDefault?6:SKIP;
    }
}
