package kr.lumi.player;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/** A session owns its queue, even when the source is a saved playlist. */
final class PlaybackQueue {
    static final int STOP=0, NEXT=1, ONE=2, ALL=3, SHUFFLE=4;
    private final List<String> normal;
    private List<String> order;
    private final Deque<String> history=new ArrayDeque<>(),forward=new ArrayDeque<>();
    private final Set<String> failed=new HashSet<>();
    private String lastPlayed;
    private int index,mode;

    PlaybackQueue(List<String> ids,String current,boolean autoplay) {
        normal=new ArrayList<>(new LinkedHashSet<>(ids));
        index=normal.indexOf(current);
        if(index<0) {
            normal.clear();
            normal.add(current);
            index=0;
        }
        order=normal;
        mode=autoplay?NEXT:STOP;
    }

    int mode() {return mode;}
    String current() {return order.get(index);}
    List<String> snapshot() {return new ArrayList<>(order);}
    int failures() {return failed.size();}

    // A reopened or edited queue may contain items whose folders have since been hidden.
    // Drop them from shuffle's backward and forward stacks as well as the visible order.
    boolean retainListed(Predicate<String> listed) {
        if(order.isEmpty())return false;
        String playing=current();
        if(!listed.test(playing))return false;
        Set<String> removed=new HashSet<>();
        for(String key:order)if(!playing.equals(key) && !listed.test(key))removed.add(key);
        if(removed.isEmpty())return true;
        order.removeAll(removed);
        if(normal!=order)normal.removeAll(removed);
        history.removeAll(removed);
        forward.removeAll(removed);
        failed.removeAll(removed);
        if(removed.contains(lastPlayed))lastPlayed=null;
        index=order.indexOf(playing);
        return true;
    }

    // Only confirmed playback belongs in the history. A missing item never becomes "previous".
    void started() {
        if(current().equals(lastPlayed))return;
        if(lastPlayed!=null) {
            history.addLast(lastPlayed);
            while(history.size()>order.size())history.removeFirst();
        }
        lastPlayed=current();
    }

    void mode(int next) {
        if(next<STOP || next>SHUFFLE || next==mode)return;
        String playing=current();
        mode=next;
        forward.clear();
        order=normal;
        if(mode==SHUFFLE) {
            Set<String> seen=new LinkedHashSet<>(history);
            seen.remove(playing);
            order=new ArrayList<>(seen);
            order.add(playing);
            List<String> pending=new ArrayList<>(normal);
            pending.removeAll(seen);
            pending.remove(playing);
            Collections.shuffle(pending);
            order.addAll(pending);
        }
        index=order.indexOf(playing);
    }

    private void edited(String playing) {
        index=order.indexOf(playing);
        forward.clear();
        if(order!=normal) {
            normal.clear();
            normal.addAll(order);
        }
    }

    void reorder(int from,int to) {
        if(from<0 || from>=order.size() || to<0 || to>=order.size() || from==to)return;
        String playing=current();
        order.add(to,order.remove(from));
        edited(playing);
    }

    void enqueue(String key,boolean next) {
        String playing=current();
        if(key.equals(playing))return;
        order.remove(key);
        order.add(next?order.indexOf(playing)+1:order.size(),key);
        edited(playing);
        if(next && (mode==STOP || mode==ONE))mode=NEXT;
    }

    // Return null only when removing the final item should close the player.
    String remove(String key) {
        String playing=current();
        if(!order.remove(key))return playing;
        if(order.isEmpty())return null;
        history.removeIf(key::equals);
        if(key.equals(lastPlayed))lastPlayed=null;
        failed.remove(key);
        edited(key.equals(playing)?order.get(index%order.size()):playing);
        return current();
    }

    boolean select(String key) {
        int target=order.indexOf(key);
        if(target<0 || target==index)return false;
        forward.clear();
        index=target;
        return true;
    }

    String neighbor(int direction) {
        if(order.size()<2 || (direction!=1 && direction!=-1))return null;
        if(mode==SHUFFLE) {
            if(direction<0)return history.peekLast();
            if(!forward.isEmpty())return forward.peekLast();
        }
        int at=index+direction;
        if(mode!=ALL && (at<0 || at>=order.size()))return null;
        return order.get(Math.floorMod(at,order.size()));
    }

    boolean canMove(int direction) {return neighbor(direction)!=null;}

    String move(int direction) {
        String next=neighbor(direction);
        if(next==null)return null;
        if(mode==SHUFFLE && direction<0) {
            history.removeLast();
            if(lastPlayed!=null)forward.addLast(lastPlayed);
            lastPlayed=null;
            index=order.indexOf(next);
        } else if(mode==SHUFFLE && !forward.isEmpty()) {
            index=order.indexOf(forward.removeLast());
        } else index=Math.floorMod(index+direction,order.size());
        return current();
    }

    // Reset the failure budget only at an actual end. A corrupt clip can render
    // its first frame and still fail on every pass through repeat-all.
    String afterEnd() {
        failed.clear();
        if(mode==STOP)return null;
        if(mode==ONE || (mode==ALL && order.size()==1))return current();
        return move(1);
    }

    String afterFailure() {
        failed.add(current());
        if(mode==ONE || failed.size()>=order.size())return null;
        String next;
        while((next=move(1))!=null)if(!failed.contains(next))return next;
        return null;
    }
}
