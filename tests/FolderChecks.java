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
        System.out.println("Directory grant checks passed.");
    }
}
