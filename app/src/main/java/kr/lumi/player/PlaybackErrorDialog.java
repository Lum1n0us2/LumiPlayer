package kr.lumi.player;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.format.DateUtils;
import android.text.format.Formatter;

import org.json.JSONObject;

/** The two Android library layouts use the same recovery actions, including in offline mode. */
final class PlaybackErrorDialog {
    private PlaybackErrorDialog() {}

    private static AlertDialog.Builder dialog(Activity owner,boolean dark) {
        return new AlertDialog.Builder(owner,dark?android.R.style.Theme_Material_Dialog_Alert:
                android.R.style.Theme_Material_Light_Dialog_Alert);
    }

    static void show(Activity owner,boolean dark,PlaybackIssue issue,JSONObject row,Runnable pick,Runnable retry) {
        AlertDialog.Builder builder=dialog(owner,dark).setTitle("동영상을 열 수 없습니다")
                .setMessage(issue.message).setNegativeButton("닫기",null);
        Runnable info=()->showInfo(owner,dark,row);
        Runnable action=switch(issue) {
            case PERMISSION,MISSING -> pick;
            case FORMAT -> row==null?null:info;
            default -> retry;
        };
        if(action!=null)builder.setPositiveButton(issue.action,(d,w)->action.run());
        if(issue==PlaybackIssue.UNKNOWN || issue==PlaybackIssue.READ) {
            if(row!=null)builder.setNeutralButton("파일 정보",(d,w)->info.run());
            else builder.setNeutralButton("파일 다시 선택",(d,w)->pick.run());
        }
        builder.show();
    }

    private static void showInfo(Activity owner,boolean dark,JSONObject row) {
        StringBuilder description=new StringBuilder(row.optString("name","동영상"));
        String type=row.optString("mime","");
        if(!type.isEmpty())description.append("\n형식  ").append(type);
        long size=row.optLong("size",0),seconds=row.optLong("duration",0);
        if(size>0)description.append("\n크기  ").append(Formatter.formatFileSize(owner,size));
        if(seconds>0)description.append("\n길이  ").append(DateUtils.formatElapsedTime(seconds));
        int width=row.optInt("width",0),height=row.optInt("height",0);
        if(width>0 && height>0)description.append("\n해상도  ").append(width).append(" × ").append(height);
        String path=row.optString("path","");
        if(!path.isEmpty())description.append("\n폴더  ").append(path);
        dialog(owner,dark).setTitle("파일 정보").setMessage(description).setPositiveButton("확인",null).show();
    }
}
