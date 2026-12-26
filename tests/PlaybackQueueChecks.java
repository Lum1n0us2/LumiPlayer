package kr.lumi.player;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class PlaybackQueueChecks {
    public static void main(String[] args) {
        List<String> ids=new ArrayList<>(List.of("A","B","C","D","B"));
        PlaybackQueue queue=new PlaybackQueue(ids,"B",false);
        ids.clear();
        assert queue.afterEnd()==null;
        assert queue.move(-1).equals("A") && !queue.canMove(-1);
        assert queue.move(-1)==null && queue.current().equals("A");
        queue.mode(PlaybackQueue.NEXT);
        assert queue.afterEnd().equals("B");
        queue.mode(PlaybackQueue.ONE);
        assert queue.afterEnd().equals("B");
        assert queue.move(1).equals("C");
        assert queue.move(1).equals("D");
        assert !queue.canMove(1) && queue.canMove(-1);
        queue.mode(PlaybackQueue.NEXT);
        assert queue.afterEnd()==null;
        queue.mode(PlaybackQueue.ALL);
        assert queue.afterEnd().equals("A");
        assert queue.move(-1).equals("D");
        for(int i=0;i<100;i++) {
            queue.mode(PlaybackQueue.SHUFFLE);
            assert !queue.canMove(-1) && queue.current().equals("D");
            Set<String> seen=new HashSet<>();
            String previous=queue.current();
            seen.add(previous);
            for(int j=0;j<3;j++) {
                String next=queue.afterEnd();
                assert seen.add(next);
                assert queue.move(-1).equals(previous);
                assert queue.move(1).equals(next);
                previous=next;
            }
            assert seen.equals(Set.of("A","B","C","D")) && queue.afterEnd()==null;
            queue.mode(PlaybackQueue.NEXT);
            assert queue.current().equals(previous);
            while(queue.canMove(1))queue.move(1);
        }
        queue=new PlaybackQueue(List.of("A"),"B",true);
        assert queue.current().equals("B") && queue.afterEnd()==null;
        queue.mode(PlaybackQueue.ALL);
        assert queue.afterEnd().equals("B") && !queue.canMove(1);
        System.out.println("Queue snapshot, boundaries, autoplay, single/all repeat and shuffle checks passed.");
    }
}
