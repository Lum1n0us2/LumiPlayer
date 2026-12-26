package kr.lumi.player;

import java.nio.file.Files;
import java.nio.file.Path;

/** Host test using real markers in a temporary directory, without Android dependencies. */
public final class ListFilterChecks {
    public static void main(String[] args) throws Exception {
        Path root=Files.createTempDirectory("lumi-filter");
        Path trip=Files.createDirectory(root.resolve("Trip"));
        Path trips=Files.createDirectory(root.resolve("Trips"));
        Path day=Files.createDirectory(trip.resolve("Day"));
        Path marker=Files.createFile(trip.resolve(".nomedia"));
        try {
            for(boolean recognize:new boolean[]{true,false}) {
                for(boolean hidden:new boolean[]{false,true}) {
                    ListFilter filter=new ListFilter(recognize,hidden);
                    assert filter.include("Trip/","clip.mp4",trip.toFile())==!recognize;
                    assert filter.include("Trip/Day/","clip.mp4",day.toFile())==!recognize;
                    assert filter.include("Trip/Day/",".clip.mp4",day.toFile())==(hidden && !recognize);
                    assert filter.include("Movies/","clip.mp4",root.toFile());
                    assert filter.include("Movies/",".clip.mp4",root.toFile())==hidden;
                    assert filter.include(".secret/Day/","clip.mp4",null)==hidden;
                    assert filter.include("DCIM/.secret/Day/","clip.mp4",null)==hidden;
                    assert filter.include("DCIM/Trip.1/","clip.mp4",null);
                    assert !filter.include("Trip/",".nomedia",null);
                    assert filter.include("Trips/","clip.mp4",trips.toFile());
                    assert !filter.include("Movies/",".pending-clip.mp4",null);
                    assert !filter.include("Movies/",".trashed-clip.mp4",null);
                }
            }
            Files.delete(marker);
            assert new ListFilter(true,false).include("Trip/Day/","clip.mp4",day.toFile());
        } finally {
            Files.deleteIfExists(marker);
            Files.delete(day);
            Files.delete(trip);
            Files.delete(trips);
            Files.delete(root);
        }
        System.out.println("Marker and hidden path checks passed.");
    }
}
