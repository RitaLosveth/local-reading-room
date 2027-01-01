package com.rita.pdftool;

import android.content.Context;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** One decode at a time. A canceled or superseded keyframe must never replace the current one. */
final class VideoScrubPreview {
    private final Context app;
    private final ImageView preview;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private Future<?> task;
    private volatile int generation;
    private volatile int target;
    private int last = -1;
    private boolean running;
    private Uri source;
    private final Runnable start=this::decode;

    VideoScrubPreview(Context host, FrameLayout frame) {
        app=host.getApplicationContext();
        preview=new ImageView(host);
        preview.setBackground(Ui.rect(0xee111111,Ui.dp(host,8)));
        preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        preview.setPadding(4,4,4,4);
        preview.setVisibility(View.GONE);
        preview.setContentDescription("拖动位置附近的关键帧");
        frame.addView(preview,new FrameLayout.LayoutParams(Ui.dp(host,160),Ui.dp(host,90),Gravity.CENTER));
    }
    void show(Uri uri,int ms) {
        if (!uri.equals(source)) {
            cancel();
            source=uri;
        }
        target=ms/300*300;
        if (last>=0 && Math.abs(last-target)>1000) preview.setVisibility(View.GONE);
        if (!running && target!=last) {
            running=true;
            main.postDelayed(start,70);
        }
    }
    void cancel() {
        generation++;
        main.removeCallbacks(start);
        if (task!=null) task.cancel(true);
        running=false;
        source=null;
        last=-1;
        preview.setVisibility(View.GONE);
        preview.setImageDrawable(null);
    }
    void close() { cancel(); io.shutdownNow(); }

    private void decode() {
        int token=generation;
        Uri uri=source;
        if (uri==null) { running=false; return; }
        task=io.submit(() -> {
            if (token!=generation) return;
            int ms=target;
            Bitmap bitmap=frame(uri,ms);
            main.post(() -> {
                if (token!=generation) return;
                running=false;
                last=ms;
                if (target!=ms) {
                    show(uri,target);
                    return;
                }
                preview.setImageBitmap(bitmap);
                preview.setVisibility(bitmap==null ? View.GONE : View.VISIBLE);
            });
        });
    }

    private Bitmap frame(Uri uri,int ms) {
        MediaMetadataRetriever decoder=null;
        try {
            decoder=new MediaMetadataRetriever();
            if (VideoHistory.isLocalFile(uri)) decoder.setDataSource(uri.getPath());
            else decoder.setDataSource(app,uri);
            if (Thread.currentThread().isInterrupted()) return null;
            int opt=MediaMetadataRetriever.OPTION_CLOSEST_SYNC;
            if (Build.VERSION.SDK_INT>=27) { // api-guard: 27
                return decoder.getScaledFrameAtTime(ms*1000L,opt,320,180);
            }
            int w=Integer.parseInt(decoder.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
            int h=Integer.parseInt(decoder.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
            if (w<=0 || h<=0 || (long)w*h>2100000L) return null;
            Bitmap raw=decoder.getFrameAtTime(ms*1000L,opt);
            if (raw==null || raw.getWidth()<=320 && raw.getHeight()<=180) return raw;
            float ratio=Math.min(320f/raw.getWidth(),180f/raw.getHeight());
            Bitmap fit=Bitmap.createScaledBitmap(raw, Math.max(1, Math.round(raw.getWidth()*ratio)),
                    Math.max(1, Math.round(raw.getHeight()*ratio)),true);
            if (fit!=raw) raw.recycle();
            return fit;
        } catch (RuntimeException | OutOfMemoryError ignored) { return null; }
        finally {
            if (decoder!=null) try { decoder.release(); } catch (IOException | RuntimeException ignored) { }
        }
    }
}
