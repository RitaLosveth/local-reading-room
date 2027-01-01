package com.rita.pdftool;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.provider.OpenableColumns;
import java.io.File;
import java.util.function.Consumer;

/** Documents can report an unknown size (distinct from an empty file). Never read the stream to measure it. */
final class VideoFileInfo {
    private VideoFileInfo() { }

    static long size(Context context, Uri uri) {
        if (VideoHistory.isLocalFile(uri)) {
            File file = new File(uri.getPath());
            return file.isFile() ? file.length() : -1;
        }
        // https://developer.android.com/reference/android/provider/OpenableColumns#SIZE
        try (Cursor cursor = context.getContentResolver().query(uri, new String[]{OpenableColumns.SIZE}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) return cursor.getLong(0);
        } catch (RuntimeException ignored) { }
        return -1;
    }

    private static int number(MediaFormat format, String key) {
        if (!format.containsKey(key)) return 0;
        try { return format.getInteger(key); }
        catch (RuntimeException ignored) {
            try { return Math.round(format.getFloat(key)); }
            catch (RuntimeException unsupported) { return 0; }
        }
    }

    private static String tracks(Context app, Uri uri, long bytes) {
        MediaExtractor extractor=null;
        StringBuilder info=new StringBuilder();
        long duration=0;
        try {
            extractor=new MediaExtractor();
            if (VideoHistory.isLocalFile(uri)) extractor.setDataSource(uri.getPath());
            else extractor.setDataSource(app,uri,null);
            int count=extractor.getTrackCount();
            for (int i=0;i<Math.min(count,32);i++) {
                MediaFormat f=extractor.getTrackFormat(i);
                String mime=f.getString(MediaFormat.KEY_MIME);
                info.append("\n\n轨道 ").append(i+1).append(" · ").append(mime==null ? "未知" : mime);
                int w=number(f,MediaFormat.KEY_WIDTH), h=number(f,MediaFormat.KEY_HEIGHT);
                int rate=number(f,MediaFormat.KEY_FRAME_RATE), bit=number(f,MediaFormat.KEY_BIT_RATE);
                int hz=number(f,MediaFormat.KEY_SAMPLE_RATE), channels=number(f,MediaFormat.KEY_CHANNEL_COUNT);
                if (w>0 && h>0) info.append("\n").append(w).append(" × ").append(h);
                if (rate>0) info.append("  约 ").append(rate).append(" 帧/秒");
                if (hz>0) info.append("\n").append(hz).append(" Hz");
                if (channels>0) info.append("  ").append(channels).append(" 声道");
                if (bit>0) info.append("  ").append(bit/1000).append(" kb/s");
                if (f.containsKey(MediaFormat.KEY_DURATION)) duration=Math.max(duration,f.getLong(MediaFormat.KEY_DURATION));
            }
            if (bytes>0 && duration>0) info.insert(0,"\n平均总码率约 "+Math.round(bytes*8000d/duration)+" kb/s");
            if (count>32) info.append("\n仅显示前 32 条轨道");
        } catch (java.io.IOException | RuntimeException ignored) { }
        finally { if (extractor!=null) extractor.release(); }
        return info.length()==0 ? "\n当前文件未提供可读的轨道信息" : info.toString();
    }

    static void show(Activity host, Uri uri, String title, String detail, Consumer<AlertDialog> onShown) {
        String ext = VideoFormats.extension(title).toUpperCase(java.util.Locale.ROOT);
        String summary = "名称：" + title + "\n格式：" + (ext.isEmpty() ? "视频" : ext)
                + (detail.isEmpty() ? "" : "\n" + detail);
        AlertDialog dialog = AppDialogs.builder(host).setTitle("文件信息")
                .setMessage(summary + "\n大小：正在读取…").setPositiveButton("知道了", null).show();
        onShown.accept(dialog);
        Context app = host.getApplicationContext();
        new Thread(() -> {
            long bytes=size(app,uri);
            String metadata=tracks(app,uri,bytes);
            host.runOnUiThread(() -> {
                if (dialog.isShowing() && !host.isDestroyed())
                    dialog.setMessage(summary + "\n大小：" + (bytes < 0 ? "未知" : Util.size(bytes)) + metadata);
            });
        },"video-track-info").start();
    }
}
