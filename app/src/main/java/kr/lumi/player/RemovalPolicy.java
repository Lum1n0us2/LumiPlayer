package kr.lumi.player;

/** Applies to individual, confirmed video entries, never directories. */
enum RemovalPolicy {
    TRASH, CONFIRM_PERMANENT, SKIP;

    static RemovalPolicy choose(boolean isVideo,boolean supportsTrash,boolean includesFolder,long size) {
        if(!isVideo)return SKIP;
        if(supportsTrash)return TRASH;
        // Refuse an irreversible operation when we cannot show the entire size.
        return includesFolder || size<0?SKIP:CONFIRM_PERMANENT;
    }
}
