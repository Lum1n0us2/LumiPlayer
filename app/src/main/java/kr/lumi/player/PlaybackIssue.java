package kr.lumi.player;

import static androidx.media3.common.PlaybackException.*;

import java.io.FileNotFoundException;
import java.io.IOException;

/** Do not guess at a missing codec or a lost permission from a generic read failure. */
enum PlaybackIssue {
    PERMISSION("동영상을 읽을 권한이 없습니다. 파일을 다시 선택해 주세요.", "파일 다시 선택"),
    MISSING("파일을 찾을 수 없습니다. 위치를 확인하고 다시 선택해 주세요.", "파일 다시 선택"),
    READ("동영상을 읽지 못했습니다. 잠시 후 다시 시도해 주세요.", "다시 시도"),
    FORMAT("이 기기에서는 영상이나 오디오 형식을 지원하지 않습니다.", "파일 정보"),
    UNKNOWN("이 동영상을 재생할 수 없습니다.", "다시 시도");

    final String message,action;
    PlaybackIssue(String message,String action) {
        this.message=message;
        this.action=action;
    }

    static PlaybackIssue classify(int code,Throwable cause) {
        boolean missing=false,io=false;
        for(int depth=0;cause!=null && depth<12;depth++,cause=cause.getCause()) {
            if(cause instanceof SecurityException)return PERMISSION;
            if(cause instanceof FileNotFoundException)missing=true;
            if(cause instanceof IOException)io=true;
        }
        switch(code) {
            case ERROR_CODE_PERMISSION_DENIED:
            case ERROR_CODE_IO_NO_PERMISSION:return PERMISSION;
            case ERROR_CODE_IO_FILE_NOT_FOUND:return MISSING;
            case ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED:
            case ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED:
            case ERROR_CODE_DECODING_FORMAT_UNSUPPORTED:
            case ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES:
            case ERROR_CODE_NOT_SUPPORTED:return FORMAT;
            case ERROR_CODE_IO_UNSPECIFIED:
            case ERROR_CODE_IO_NETWORK_CONNECTION_FAILED:
            case ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT:
            case ERROR_CODE_TIMEOUT:return missing?MISSING:READ;
            default:
                if(missing)return MISSING;
                return code==0 && io?READ:UNKNOWN;
        }
    }
}
