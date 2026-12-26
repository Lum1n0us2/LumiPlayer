package kr.lumi.player;

import android.content.ContentResolver;
import android.content.UriPermission;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.MediaStore;
import android.provider.OpenableColumns;

import androidx.media3.extractor.text.Subtitle;
import androidx.media3.extractor.text.SubtitleParser;
import androidx.media3.extractor.text.ssa.SsaParser;
import androidx.media3.extractor.text.subrip.SubripParser;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.TreeMap;

/** File I/O and parsing run off the UI thread. Only the video's own directory is queried. */
@androidx.annotation.OptIn(markerClass=androidx.media3.common.util.UnstableApi.class)
final class CaptionFile {
    final String name;
    final Subtitle timeline;

    CaptionFile(String name,String text) throws IOException {
        this.name=name;
        String suffix=name.toLowerCase(Locale.ROOT);
        boolean ass=suffix.endsWith(".ass") || suffix.endsWith(".ssa");
        if(suffix.endsWith(".smi") || suffix.endsWith(".sami"))text=CaptionText.samiToSrt(text);
        else if(!ass && !suffix.endsWith(".srt"))throw new IOException("SRT, SMI, ASS 자막 파일을 선택해 주세요");
        if(text.trim().isEmpty())throw new IOException("표시할 자막이 없습니다");
        byte[] utf8=text.getBytes(StandardCharsets.UTF_8);
        SubtitleParser parser=ass?new SsaParser():new SubripParser();
        timeline=parser.parseToLegacySubtitle(utf8,0,utf8.length);
        if(timeline.getEventTimeCount()==0)throw new IOException("자막의 시간 정보를 읽을 수 없습니다");
    }

    static CaptionFile selected(ContentResolver resolver,Uri uri) throws IOException {
        if(!ContentResolver.SCHEME_CONTENT.equals(uri.getScheme()))throw new IOException("파일을 열 수 없습니다");
        try(Cursor c=resolver.query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)) {
            if(c!=null && c.moveToFirst() && !c.isNull(0))return read(resolver,uri,c.getString(0));
        }
        throw new IOException("파일 이름을 확인할 수 없습니다");
    }
    private static CaptionFile read(ContentResolver resolver,Uri uri,String name) throws IOException {
        try(InputStream stream=resolver.openInputStream(uri)) {
            return new CaptionFile(name,CaptionText.read(stream));
        }
    }

    private static final class Match {
        final String name;
        final Uri uri;
        Match(String name,Uri uri) {this.name=name;this.uri=uri;}
    }

    static CaptionFile sibling(ContentResolver resolver,VideoLibrary.Target video) {
        TreeMap<Integer,Match> found=new TreeMap<>();
        String path=video.path;
        if(LinkedFolders.AUTHORITY.equals(video.uri.getAuthority())) {
            String doc=LinkedFolders.path(DocumentsContract.getDocumentId(video.uri));
            path=doc.substring(0,doc.lastIndexOf('/')+1);
        } else if(!MediaStore.AUTHORITY.equals(video.uri.getAuthority()))return null;
        for(UriPermission grant:resolver.getPersistedUriPermissions()) {
            Uri tree=grant.getUri();
            if(!grant.isReadPermission() || !LinkedFolders.AUTHORITY.equals(tree.getAuthority())
                    || !DocumentsContract.isTreeUri(tree))continue;
            String root=DocumentsContract.getTreeDocumentId(tree);
            String prefix=LinkedFolders.path(root)+"/";
            if(!path.startsWith(prefix))continue;
            String parent=root+path.substring(prefix.length()-1,path.length()-1);
            Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,parent);
            try(Cursor c=resolver.query(children,new String[]{Document.COLUMN_DISPLAY_NAME,Document.COLUMN_DOCUMENT_ID},
                    null,null,null)) {
                while(c!=null && c.moveToNext()) {
                    String name=c.getString(0),doc=c.getString(1);
                    int rank=CaptionText.priority(video.name,name);
                    if(rank>=0 && (parent+"/"+name).equals(doc))
                        found.put(rank,new Match(name,DocumentsContract.buildDocumentUriUsingTree(tree,doc)));
                }
            } catch(RuntimeException ignored) { /* The user may have removed this folder. */ }
        }

        if(video.legacyFile!=null) {
            File dir=new File(video.legacyFile).getParentFile();
            File[] files=dir==null?null:dir.listFiles();
            if(files!=null)for(File file:files) {
                int rank=CaptionText.priority(video.name,file.getName());
                if(rank>=0 && file.isFile() && file.canRead())
                    found.putIfAbsent(rank,new Match(file.getName(),Uri.fromFile(file)));
            }
        } else if(Build.VERSION.SDK_INT>=29 && MediaStore.AUTHORITY.equals(video.uri.getAuthority())) {
            String volume=MediaStore.getVolumeName(video.uri);
            String prefix=LinkedFolders.prefix(MediaStore.VOLUME_EXTERNAL_PRIMARY.equals(volume)?"primary":volume);
            Uri collection=MediaStore.Files.getContentUri(volume);
            if(path.startsWith(prefix))try(Cursor c=resolver.query(collection,
                    new String[]{OpenableColumns.DISPLAY_NAME,MediaStore.MediaColumns._ID},
                    MediaStore.MediaColumns.RELATIVE_PATH+"=?",new String[]{path.substring(prefix.length())},null)) {
                while(c!=null && c.moveToNext()) {
                    String name=c.getString(0);
                    int rank=CaptionText.priority(video.name,name);
                    if(rank>=0)found.putIfAbsent(rank,new Match(name,Uri.withAppendedPath(collection,c.getString(1))));
                }
            } catch(RuntimeException ignored) { /* Scoped storage can hide text files. */ }
        }
        for(Match match:found.values()) {
            try {return read(resolver,match.uri,match.name);}
            catch(IOException | RuntimeException ignored) { /* Try another format without interrupting playback. */ }
        }
        return null;
    }
}
