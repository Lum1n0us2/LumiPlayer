package kr.lumi.player;
class FolderChecks {
    public static void main(String[] args) {
        String primary="primary:DCIM/여행";
        assert FileActions.matchesDirectory(primary,primary);
        assert FileActions.matchesDirectory("A35F-8C79:영상/Day 1","a35f-8c79:영상/Day 1");
        assert !FileActions.matchesDirectory("primary:","primary:");
        assert !FileActions.matchesDirectory(primary,"primary:DCIM");
        assert !FileActions.matchesDirectory(primary,"primary:Movies/여행");
        assert !FileActions.matchesDirectory(primary,"primary:DCIM/여행/Day 1");
        assert !FileActions.matchesDirectory(primary,"primary:DCIM/여행기");
        assert !FileActions.matchesDirectory(primary,"0000-0000:DCIM/여행");
        assert !FileActions.matchesDirectory(primary,null);
        assert StoragePaths.path(primary+"/clip.mp4").equals("DCIM/여행/clip.mp4");
        String external=StoragePaths.path("A35F-8C79:영상/Day 1/clip.mp4");
        assert external.equals(StoragePaths.prefix("a35f-8c79")+"영상/Day 1/clip.mp4");
        assert !external.equals(StoragePaths.path("primary:영상/Day 1/clip.mp4"));
        assert StoragePaths.path("invalid").isEmpty();
        for(boolean folder:new boolean[]{true,false}) {
            for(boolean trash:new boolean[]{true,false}) {
                // A photo, sidecar, subtitle or directory can never be a deletion target.
                assert RemovalPolicy.choose(false,trash,folder,256)==RemovalPolicy.SKIP;
            }
            assert RemovalPolicy.choose(true,true,folder,1024)==RemovalPolicy.TRASH;
            assert RemovalPolicy.choose(true,false,folder,-1)==RemovalPolicy.SKIP;
        }
        assert RemovalPolicy.choose(true,false,true,1024)==RemovalPolicy.SKIP;
        assert RemovalPolicy.choose(true,false,false,1024)==RemovalPolicy.CONFIRM_PERMANENT;
        System.out.println("Directory grant and storage path checks passed.");
    }
}
