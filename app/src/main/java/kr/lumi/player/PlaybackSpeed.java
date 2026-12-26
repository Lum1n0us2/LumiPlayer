package kr.lumi.player;

/** Confirm the effective rate; some players silently clamp an unsupported request. */
final class PlaybackSpeed {
    interface Setter { float set(float rate); }

    static boolean valid(float rate) {return rate>=.25f && rate<=4f;}

    static boolean apply(float current,float requested,Setter setter) {
        if(!valid(requested))return false;
        try {
            if(setter.set(requested)==requested)return true;
        } catch(IllegalArgumentException | IllegalStateException unsupported) {
            // A renderer may already have changed the clock before rejecting the rate.
        }
        try {setter.set(current);}
        catch(IllegalArgumentException | IllegalStateException unavailable) { /* Player shutting down. */ }
        return false;
    }
}
