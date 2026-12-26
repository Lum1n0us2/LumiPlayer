package kr.lumi.player;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

/** Verify that WebView can actually load every script, stylesheet and icon in the built APK. */
final class AssetChecks {
    public static void main(String[] args) throws Exception {
        var links=Pattern.compile("(?:src|href)=\"([^\"]+)\"").matcher(Files.readString(Path.of("web/index.html")));
        int count=0;
        try(ZipFile apk=new ZipFile("app/build/outputs/apk/debug/app-debug.apk")) {
            while(links.find()) {
                String name=links.group(1);
                assert MainActivity.LocalAssets.UI_ASSET.matcher(name).matches():"Blocked by WebView: "+name;
                assert apk.getEntry("assets/"+name)!=null:"Missing from APK: "+name;
                count++;
            }
        }
        assert count>0;
        assert !MainActivity.LocalAssets.UI_ASSET.matcher("../player.js").matches();
        assert !MainActivity.LocalAssets.UI_ASSET.matcher("demo/clip.mp4").matches();
        System.out.println("Bundled WebView assets checked: "+count);
    }
}
