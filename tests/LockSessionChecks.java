package kr.lumi.player;

final class LockSessionChecks {
    public static void main(String[] args) {
        for(int minutes:new int[]{0,1,5}) {
            LockSession session=new LockSession();
            assert session.remaining(1)==0;
            session.authorize();
            assert session.remaining(1000)==-1;
            long end=1000+60000L*minutes;
            session.leave(minutes,1000);
            session.leave(5,1050);
            assert session.remaining(1000)==minutes*60000L;
            if(minutes!=0)assert session.remaining(end-1)==1;
            assert session.remaining(end)==0;
            assert session.remaining(end+300000)==0;
            session.leave(5,end+400000);
            assert session.remaining(end+400000)==0;
            session.authorize();
            session.leave(5,end+500000);
            session.authorize();
            assert session.remaining(end+1000000)==-1;
        }
        System.out.println("Cold start, immediate, 1/5 minute lock, repeated background and early return passed.");
    }
}
