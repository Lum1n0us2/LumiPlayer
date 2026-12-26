package kr.lumi.player;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Function;

class FolderAnchorChecks {
    public static void main(String[] args) {
        Function<String,String> key=Function.identity();
        ArrayList<String> folders=new ArrayList<>();
        for(int i=1;i<=100;i++)folders.add("폴더 "+i+"/");
        FolderAnchor anchor=new FolderAnchor(folders,key,79,-33);
        assert anchor.top==-33;
        assert anchor.locate(folders,key)==79;
        folders.add(0,"새 폴더/");
        assert anchor.locate(folders,key)==80;
        Collections.reverse(folders);
        assert folders.get(anchor.locate(folders,key)).equals("폴더 80/");
        folders.remove("폴더 80/");
        assert folders.get(anchor.locate(folders,key)).equals("폴더 81/");
        folders.remove("폴더 81/");
        assert folders.get(anchor.locate(folders,key)).equals("폴더 79/");
        assert anchor.locate(List.of("폴더 77/","폴더 82/"),key)==1;
        assert anchor.locate(List.of("다른 폴더/","다른 파일"),key)==1;
        assert anchor.locate(List.of(),key)==-1;
        System.out.println("Folder scroll anchor checks passed.");
    }
}
