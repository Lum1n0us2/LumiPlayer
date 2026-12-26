package kr.lumi.player;

import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Set;

/** Same 50k MediaIndex fixture as LibraryIndexChecks. No database or thumbnail decoding. */
public final class DeltaBenchmark {
    private static long pass() {
        var clock=ManagementFactory.getThreadMXBean();
        MediaIndex.Delta delta=new MediaIndex.Delta();
        for(long i=0;i<50_000;i++)delta.remember(i,100L,1024);
        long start=clock.getCurrentThreadCpuTime();
        for(long i=1;i<=50_000;i++)delta.visit(i,i==34?101:100,1024);
        long elapsed=clock.getCurrentThreadCpuTime()-start;
        if(!delta.previous.keySet().equals(Set.of(0L)) || !delta.changed.equals(Arrays.asList(34L,50_000L)))
            throw new AssertionError("Unexpected change set");
        return elapsed;
    }

    public static void main(String[] args) {
        for(int i=0;i<50;i++)pass();
        double[] samples=new double[5];
        for(int run=0;run<samples.length;run++) {
            long total=0;
            for(int i=0;i<100;i++)total+=pass();
            samples[run]=total/100_000_000d;
        }
        System.out.println("50k generation visits (ms of CPU per pass) "+Arrays.toString(samples));
        Arrays.sort(samples);
        System.out.println("Median "+samples[2]);
    }
}
