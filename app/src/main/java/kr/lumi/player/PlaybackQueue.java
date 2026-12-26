package kr.lumi.player;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;

/** The order is fixed when a video opens, even when playback changes the library's sort order. */
final class PlaybackQueue {
    static final int STOP=0, NEXT=1, ONE=2, ALL=3, SHUFFLE=4;
    private final List<String> original;
    private List<String> order;
    private int index,mode;

    PlaybackQueue(List<String> ids,String current,boolean autoplay) {
        original=new ArrayList<>(new LinkedHashSet<>(ids));
        index=original.indexOf(current);
        if(index<0) {
            original.clear();
            original.add(current);
            index=0;
        }
        order=original;
        mode=autoplay?NEXT:STOP;
    }

    int mode() {return mode;}
    String current() {return order.get(index);}

    void mode(int next) {
        if(next<STOP || next>SHUFFLE || next==mode)return;
        String playing=current();
        mode=next;
        order=original;
        if(mode==SHUFFLE) {
            // Keep the current video first, then visit every other item once.
            order=new ArrayList<>(original);
            order.remove(playing);
            Collections.shuffle(order);
            order.add(0,playing);
        }
        index=order.indexOf(playing);
    }

    boolean canMove(int direction) {
        if(order.size()==1 || (direction!=1 && direction!=-1))return false;
        return mode==ALL || (index+direction>=0 && index+direction<order.size());
    }

    String move(int direction) {
        if(!canMove(direction))return null;
        index=Math.floorMod(index+direction,order.size());
        return current();
    }

    String afterEnd() {
        if(mode==STOP)return null;
        if(mode==ONE || (mode==ALL && order.size()==1))return current();
        return move(1);
    }
}
