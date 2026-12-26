package kr.lumi.player;

import android.content.ContentResolver;
import android.content.UriPermission;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;

import androidx.media3.extractor.text.Subtitle;
import androidx.media3.extractor.text.SubtitleParser;
import androidx.media3.extractor.text.ssa.SsaParser;
import androidx.media3.extractor.text.subrip.SubripParser;
import androidx.media3.extractor.text.webvtt.WebvttParser;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** File I/O and parsing run off the UI thread. Only the video's own directory is queried. */
@androidx.annotation.OptIn(markerClass=androidx.media3.common.util.UnstableApi.class)
final class CaptionFile {
    final String name,warning;
    final Uri uri;
    final Subtitle timeline;

    CaptionFile(String name,String text) throws IOException {
        this(name,text,null);
    }

    private CaptionFile(String name,String text,Uri uri) throws IOException {
        this.name=name;
        this.uri=uri;
        CaptionText.Format format=CaptionText.format(name);
        if(format==null)throw new IOException("자막은 SRT, SMI, ASS, SSA, VTT 파일을 지원합니다");
        warning=CaptionText.warning(format,text);
        if(format==CaptionText.Format.SAMI)text=CaptionText.samiToSrt(text);
        if(text.trim().isEmpty())throw new IOException("자막에 표시할 내용이 없습니다");
        byte[] utf8=text.getBytes(StandardCharsets.UTF_8);
        SubtitleParser parser=switch(format) {
            case SSA -> new SsaParser();
            case VTT -> new WebvttParser();
            case SRT,SAMI -> new SubripParser();
        };
        try {
            timeline=parser.parseToLegacySubtitle(utf8,0,utf8.length);
            if(timeline.getEventTimeCount()==0)throw new IOException("자막의 시간 정보를 읽을 수 없습니다");
        } catch(RuntimeException invalid) {
            throw new IOException("자막의 형식이나 시간 정보를 읽을 수 없습니다",invalid);
        }
    }

    static CaptionFile selected(ContentResolver resolver,Uri uri) throws IOException {
        if(!ContentResolver.SCHEME_CONTENT.equals(uri.getScheme()))throw new IOException("자막 파일을 열 수 없습니다");
        try(Cursor c=resolver.query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)) {
            if(c!=null && c.moveToFirst() && !c.isNull(0))return read(resolver,uri,c.getString(0));
        }
        throw new java.io.FileNotFoundException("자막 파일 이름을 확인할 수 없습니다");
    }

    private static CaptionFile read(ContentResolver resolver,Uri uri,String name) throws IOException {
        try(InputStream stream=resolver.openInputStream(uri)) {
            return new CaptionFile(name,CaptionText.read(stream),uri);
        }
    }

    static final class Match {
        final String name,language;
        final Uri uri;
        Match(String name,String language,Uri uri) {
            this.name=name;
            this.language=language;
            this.uri=uri;
        }
        CaptionFile read(ContentResolver resolver) throws IOException {
            return CaptionFile.read(resolver,uri,name);
        }
    }

    /** Candidates are opened to confirm access, but only the chosen track is decoded. */
    static List<Match> siblings(ContentResolver resolver,VideoLibrary.Target video) {
        Discovery search=new Discovery(resolver,video.name);
        if(video.legacyFile!=null) {
            File dir=new File(video.legacyFile).getParentFile();
            File[] files=dir==null?null:dir.listFiles();
            if(files!=null)for(File file:files) {
                if(CaptionText.format(file.getName())!=null && file.isFile() && file.canRead())
                    search.add(file.getName(),Uri.fromFile(file));
            }
        }
        String parent=directory(resolver,video.uri);
        if(parent==null && video.playbackUri!=null && !video.playbackUri.equals(video.uri))parent=directory(resolver,video.playbackUri);
        if(parent!=null) {
            search.granted(parent);
            if(Build.VERSION.SDK_INT>=29)search.indexed(parent);
        }
        List<Match> matches=new ArrayList<>(search.found.values());
        matches.sort(Comparator.comparing((Match match)->match.language)
                .thenComparingInt(match->CaptionText.priority(video.name,match.name))
                .thenComparing(match->match.name));
        return matches;
    }

    // The displayed path of a virtual document is not evidence of a physical directory.
    private static String directory(ContentResolver resolver,Uri uri) {
        if(uri==null)return null;
        try {
            if(StoragePaths.AUTHORITY.equals(uri.getAuthority()))
                return parentId(DocumentsContract.getDocumentId(uri));
            if(Build.VERSION.SDK_INT>=29 && MediaStore.AUTHORITY.equals(uri.getAuthority())) {
                String[] columns={MediaStore.MediaColumns.VOLUME_NAME,MediaStore.MediaColumns.RELATIVE_PATH};
                try(Cursor c=resolver.query(uri,columns,null,null,null)) {
                    if(c==null || !c.moveToFirst() || c.isNull(0) || c.isNull(1))return null;
                    String volume=c.getString(0),path=c.getString(1);
                    if(MediaStore.VOLUME_EXTERNAL_PRIMARY.equals(volume))volume="primary";
                    if(path.endsWith("/"))path=path.substring(0,path.length()-1);
                    return volume+":"+path;
                }
            }
        } catch(RuntimeException ignored) { /* An opaque provider or a revoked grant. */ }
        return null;
    }

    static String parentId(String id) {
        int colon=id.indexOf(':');
        if(colon<1 || id.endsWith("/") || id.endsWith(":"))return null;
        return id.substring(0,Math.max(colon+1,id.lastIndexOf('/')));
    }

    /** Verify both volume and path components before using any existing local tree grant. */
    static String directoryInTree(String parent,String root) {
        int colon=parent.indexOf(':');
        if(colon<1 || colon!=root.indexOf(':') || !root.regionMatches(true,0,parent,0,colon))return null;
        String path=parent.substring(colon+1),base=root.substring(colon+1);
        if(!path.isEmpty())for(String segment:path.split("/",-1))
            if(segment.isEmpty() || segment.equals(".") || segment.equals(".."))return null;
        if(!base.isEmpty() && !path.equals(base) && !path.startsWith(base+"/"))return null;
        return root.substring(0,colon+1)+path;
    }

    private static final class Discovery {
        final ContentResolver resolver;
        final String video;
        final Map<String,Match> found=new HashMap<>();
        Discovery(ContentResolver resolver,String video) {
            this.resolver=resolver;
            this.video=video;
        }

        void add(String name,Uri uri) {
            String language=CaptionText.language(video,name);
            if(language==null)return;
            String key=Normalizer.normalize(name,Normalizer.Form.NFC);
            if(found.containsKey(key))return;
            try(InputStream stream=resolver.openInputStream(uri)) {
                if(stream!=null)found.put(key,new Match(name,language,uri));
            } catch(IOException | RuntimeException ignored) { /* A listed file can be unreadable. */ }
        }

        void granted(String parent) {
            List<UriPermission> grants;
            try {grants=resolver.getPersistedUriPermissions();}
            catch(RuntimeException unavailable) {return;}
            for(UriPermission grant:grants) {
                Uri uri=grant.getUri();
                if(!grant.isReadPermission() || !StoragePaths.AUTHORITY.equals(uri.getAuthority()))continue;
                try {
                    if(DocumentsContract.isTreeUri(uri)) {
                        String folder=directoryInTree(parent,DocumentsContract.getTreeDocumentId(uri));
                        if(folder!=null)children(uri,folder);
                    } else {
                        String id=DocumentsContract.getDocumentId(uri);
                        String dir=parentId(id);
                        if(dir!=null && dir.equals(directoryInTree(parent,dir)))
                            add(id.substring(Math.max(id.lastIndexOf('/'),id.indexOf(':'))+1),uri);
                    }
                } catch(RuntimeException ignored) { /* A provider can revoke one grant independently. */ }
            }
        }

        private void children(Uri tree,String folder) {
            Uri collection=DocumentsContract.buildChildDocumentsUriUsingTree(tree,folder);
            String[] columns={DocumentsContract.Document.COLUMN_DOCUMENT_ID,OpenableColumns.DISPLAY_NAME};
            try(Cursor c=resolver.query(collection,columns,null,null,null)) {
                while(c!=null && c.moveToNext()) {
                    String id=c.getString(0);
                    if(id!=null && folder.equals(parentId(id)))
                        add(c.getString(1),DocumentsContract.buildDocumentUriUsingTree(tree,id));
                }
            }
        }

        @androidx.annotation.RequiresApi(29)
        void indexed(String parent) {
            int colon=parent.indexOf(':');
            String volume=parent.substring(0,colon).toLowerCase(Locale.ROOT);
            String path=parent.substring(colon+1)+"/";
            if(volume.equals("primary"))volume=MediaStore.VOLUME_EXTERNAL_PRIMARY;
            String[] columns={OpenableColumns.DISPLAY_NAME,MediaStore.MediaColumns._ID,MediaStore.MediaColumns.RELATIVE_PATH};
            try {
                Uri collection=MediaStore.Files.getContentUri(volume);
                try(Cursor c=resolver.query(collection,columns,MediaStore.MediaColumns.RELATIVE_PATH+"=?",
                        new String[]{path},null)) {
                    while(c!=null && c.moveToNext())if(path.equals(c.getString(2)))
                        add(c.getString(0),Uri.withAppendedPath(collection,c.getString(1)));
                }
            } catch(RuntimeException ignored) { /* Scoped storage can hide text files. */ }
        }
    }
}
