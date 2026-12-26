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
            queue=new PlaybackQueue(List.of("A","B","C","D"),"D",true);
            queue.started();
            queue.mode(PlaybackQueue.SHUFFLE);
            assert !queue.canMove(-1) && queue.current().equals("D");
            Set<String> seen=new HashSet<>();
            String previous=queue.current();
            seen.add(previous);
            for(int j=0;j<3;j++) {
                String next=queue.afterEnd();
                queue.started();
                assert seen.add(next);
                assert queue.move(-1).equals(previous);
                queue.started();
                assert queue.move(1).equals(next);
                queue.started();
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
        edits();
        shuffleHistory();
        failureBudget();
        hidden();
        System.out.println("Queue snapshots, drag, enqueue, removal, shuffle history and bounded failure checks passed.");
    }

    private static void hidden() {
        PlaybackQueue q=new PlaybackQueue(List.of("a","b","c","d"),"a",true);
        q.started();
        q.move(1);
        q.started();
        q.mode(PlaybackQueue.SHUFFLE);
        String nowHidden=q.move(1);
        q.started();
        assert q.move(-1).equals("b");
        q.started();
        assert q.neighbor(1).equals(nowHidden);
        assert q.retainListed(id->!id.equals("a") && !id.equals(nowHidden));
        assert q.current().equals("b") && !q.canMove(-1);
        assert q.canMove(1) && !q.neighbor(1).equals(nowHidden);
        q.mode(PlaybackQueue.ALL);
        assert !q.snapshot().contains("a") && !q.snapshot().contains(nowHidden);
        assert !q.retainListed(id->!id.equals("b"));
        assert q.current().equals("b"); // No implicit switch when the current item is hidden.
    }

    private static void edits() {
        List<String> saved=List.of("1","2","3");
        PlaybackQueue q=new PlaybackQueue(saved,"1",true);
        q.started();
        q.reorder(2,1);
        assert q.current().equals("1") && q.neighbor(1).equals("3");
        assert q.afterEnd().equals("3");
        q.started();
        q.reorder(1,0);
        assert q.current().equals("3") && q.snapshot().equals(List.of("3","1","2"));
        q.enqueue("2",true);
        assert q.neighbor(1).equals("2");
        q.enqueue("2",false);
        assert q.neighbor(1).equals("1");
        q.enqueue("4",true);
        q.enqueue("4",true);
        assert q.snapshot().equals(List.of("3","4","1","2"));
        q.snapshot().clear();
        assert q.remove("3").equals("4");
        assert q.remove("1").equals("4");
        assert q.remove("4").equals("2");
        q.mode(PlaybackQueue.ALL);
        assert q.remove("2")==null && q.snapshot().isEmpty();
        assert !q.canMove(1) && !q.canMove(-1);
        assert saved.equals(List.of("1","2","3"));

        PlaybackQueue manual=new PlaybackQueue(saved,"2",false);
        manual.enqueue("1",true);
        assert manual.afterEnd().equals("1");
        manual.mode(PlaybackQueue.ONE);
        manual.enqueue("3",true);
        assert manual.afterEnd().equals("3");
    }

    private static void shuffleHistory() {
        PlaybackQueue q=new PlaybackQueue(List.of("a","b","c","d","e"),"a",true);
        q.started();
        assert q.move(1).equals("b");
        q.started();
        q.mode(PlaybackQueue.SHUFFLE);
        assert q.snapshot().subList(0,2).equals(List.of("a","b"));
        String c=q.afterEnd();
        q.started();
        q.reorder(2,0);
        assert q.current().equals(c);
        assert q.move(-1).equals("b");
        q.started();
        assert q.move(-1).equals("a");
        q.started();
        assert q.move(1).equals("b");
        q.started();
        assert q.move(1).equals(c);
        q.started();
        q.remove("b");
        assert q.move(-1).equals("a");

        q=new PlaybackQueue(List.of("a","b","c"),"a",true);
        q.mode(PlaybackQueue.SHUFFLE);
        q.started();
        String missing=q.afterEnd();
        assert q.afterFailure()!=null;
        q.started();
        assert q.move(-1).equals("a");
        assert !q.current().equals(missing);
    }

    private static void failureBudget() {
        for(int mode:new int[]{PlaybackQueue.ALL,PlaybackQueue.NEXT,PlaybackQueue.SHUFFLE}) {
            PlaybackQueue q=new PlaybackQueue(List.of("a","b","c"),"a",true);
            q.mode(mode);
            Set<String> tried=new HashSet<>();
            do {
                q.started(); // Even a stream which decodes one frame before failing must stop.
                assert tried.add(q.current());
            } while(q.afterFailure()!=null);
            assert tried.size()==3 && q.failures()==3;
        }
        PlaybackQueue q=new PlaybackQueue(List.of("a","b","c"),"b",true);
        q.mode(PlaybackQueue.ALL);
        assert q.afterFailure().equals("c");
        assert q.afterFailure().equals("a");
        q.started();
        assert q.afterEnd().equals("b") && q.failures()==0;
        q.mode(PlaybackQueue.ONE);
        assert q.afterFailure()==null;
        q=new PlaybackQueue(List.of("a"),"a",true);
        q.mode(PlaybackQueue.ALL);
        assert q.afterFailure()==null && q.failures()==1;
    }
}
