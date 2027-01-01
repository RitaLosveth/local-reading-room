package com.rita.pdftool;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;

/** External subtitles live only in the current video session. */
final class VideoCaptions {
    static final int PICK = 7303;
    private final VideoActivity host;
    private final TextView overlay;
    private final Consumer<AlertDialog> dialogs;
    private final SharedPreferences prefs;
    private final Runnable disableEmbedded;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final List<VideoDirectory.Child> choices = new ArrayList<>();
    private final int[] colors = {Color.WHITE, 0xffffdf78, 0xff86efff, 0xffc6ffa3};
    private final String[] names = {"白色","浅黄","浅蓝","浅绿"};
    private SubtitleTrack track;
    private Future<?> job;
    private volatile int generation;
    private String source;
    private int offset, position;
    private Uri folder;
    private String video;
    private boolean compact;

    VideoCaptions(VideoActivity host, FrameLayout frame, Consumer<AlertDialog> dialogs, Runnable disableEmbedded) {
        this.host=host;
        this.dialogs=dialogs;
        this.disableEmbedded=disableEmbedded;
        prefs=host.getSharedPreferences("video_captions",0);
        overlay=Ui.text(host,"",18,Color.WHITE);
        overlay.setShadowLayer(5,1,2,Color.BLACK);
        overlay.setGravity(Gravity.CENTER);
        overlay.setMaxLines(4);
        overlay.setVisibility(View.GONE);
        overlay.setPadding(dp(10),dp(4),dp(10),dp(4));
        frame.addView(overlay,new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL));
        style(false);
    }
    private int dp(int x) {return Ui.dp(host,x);}
    void style(boolean small) {
        compact=small;
        overlay.setTextSize(small ? 11 : prefs.getInt("size",18));
        overlay.setTextColor(colors[prefs.getInt("color",0)]);
        FrameLayout.LayoutParams lp=(FrameLayout.LayoutParams)overlay.getLayoutParams();
        int level=prefs.getInt("level",0);
        lp.gravity=Gravity.CENTER_HORIZONTAL|(small || level!=2 ? Gravity.BOTTOM : Gravity.TOP);
        lp.bottomMargin=dp(small ? 4 : level==1 ? 96 : 32);
        lp.topMargin=dp(small ? 0 : 28);
        overlay.setLayoutParams(lp);
    }
    private void toast(String msg) { Toast.makeText(host,msg,Toast.LENGTH_SHORT).show(); }

    private int cancel() {
        if (job!=null) job.cancel(true);
        return ++generation;
    }
    void close() { cancel(); io.shutdownNow(); }
    void off() {
        cancel();
        track=null;
        source=null;
        overlay.setText("");
        overlay.setVisibility(View.GONE);
    }
    boolean active() { return track!=null; }
    void update(int ms) {
        position=ms;
        if (track==null) return;
        String text=track.at((long)ms-offset);
        if (!text.contentEquals(overlay.getText())) {
            overlay.setText(text);
            overlay.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
        }
    }

    void change(Uri parent, String name) {
        off();
        choices.clear();
        offset=0;
        folder=parent;
        video=name;
        if (prefs.getBoolean("auto",true)) scan(true);
    }

    private boolean valid(int token) {
        return token==generation && !host.isDestroyed() && !host.isFinishing();
    }
    private void scan(boolean automatic) {
        if (folder==null || video==null) {
            if (!automatic) toast("只有单文件权限，请手动选择字幕");
            return;
        }
        int token=cancel();
        Uri parent=folder;
        String name=video;
        job=io.submit(() -> {
            try {
                List<VideoDirectory.Child> result=VideoDirectory.children(host.getApplicationContext(),parent,
                        new VideoFolderBlocks(host).entries(),() -> generation!=token,name);
                result.sort((a,b) -> {
                    int priority=SubtitleTrack.match(name,b.name)-SubtitleTrack.match(name,a.name);
                    return priority!=0 ? priority : Util.naturalCompare(a.name,b.name);
                });
                host.runOnUiThread(() -> {
                    if (!valid(token)) return;
                    choices.clear();
                    choices.addAll(result);
                    if (!automatic) {
                        if (choices.isEmpty()) toast("未找到同名字幕，可手动选择");
                        menu();
                    } else if (!choices.isEmpty()) load(choices.get(0).uri,choices.get(0).name,false);
                });
            } catch (IOException | RuntimeException e) {
                if (!automatic) host.runOnUiThread(() -> {
                    if (valid(token)) toast("无法访问目录，请手动选择字幕");
                });
            }
        });
    }

    private SubtitleTrack read(Uri uri) throws IOException {
        try (InputStream in=VideoHistory.isLocalFile(uri) ? new FileInputStream(uri.getPath())
                : host.getContentResolver().openInputStream(uri)) {
            if (in==null) throw new IOException();
            ByteArrayOutputStream data=new ByteArrayOutputStream();
            byte[] buffer=new byte[8192];
            int n;
            while ((n=in.read(buffer))!=-1) {
                if (Thread.currentThread().isInterrupted() || data.size()+n>4*1024*1024) throw new IOException();
                data.write(buffer,0,n);
            }
            byte[] bytes=data.toByteArray();
            int breaks=0;
            for (byte b:bytes) if (b==10 && ++breaks>200000) throw new IOException();
            String text=new String(bytes,StandardCharsets.UTF_8);
            if (bytes.length>=2 && (bytes[0]==-1 && bytes[1]==-2 || bytes[0]==-2 && bytes[1]==-1))
                text=new String(bytes,StandardCharsets.UTF_16);
            else if (text.indexOf('\ufffd')>=0) text=new String(bytes,"GB18030");
            return SubtitleTrack.parse(text);
        }
    }

    void load(Uri uri,String title,boolean explicit) {
        int token=cancel();
        job=io.submit(() -> {
            try {
                SubtitleTrack parsed=read(uri);
                if (parsed.size()==0) throw new IOException();
                host.runOnUiThread(() -> {
                    if (!valid(token)) return;
                    track=parsed;
                    source=title;
                    disableEmbedded.run();
                    update(position);
                    if (explicit) toast("已加载 "+parsed.size()+" 条字幕");
                });
            } catch (IOException | RuntimeException | OutOfMemoryError e) {
                if (explicit) host.runOnUiThread(() -> {
                    if (valid(token)) toast("无法读取字幕，请选择 4 MB 以内的 SRT、ASS 或 VTT");
                });
            }
        });
    }

    private void choose(String label,String key,String[] options,int current,int[] values) {
        dialogs.accept(AppDialogs.builder(host).setTitle(label).setSingleChoiceItems(options,current,(d,i) -> {
            prefs.edit().putInt(key,values==null ? i : values[i]).apply();
            d.dismiss();
            style(compact);
            menu();
        }).setNegativeButton("返回",(d,i) -> menu()).show());
    }
    void menu() {
        List<VideoDirectory.Child> files=new ArrayList<>(choices);
        boolean auto=prefs.getBoolean("auto",true);
        int size=prefs.getInt("size",18);
        List<String> labels=new ArrayList<>();
        java.util.Collections.addAll(labels,"手动选择 SRT / ASS / VTT","搜索同名字幕",auto ? "✓  自动加载同名字幕" : "自动加载同名字幕",
                "关闭本集外挂字幕","字号 · "+size,"颜色 · "+names[prefs.getInt("color",0)],"位置",
                "提前 0.5 秒","延后 0.5 秒","恢复同步");
        for (VideoDirectory.Child child:files) labels.add(child.name);
        dialogs.accept(AppDialogs.builder(host).setTitle((source==null ? "外挂字幕" : source)+" · "+offset+" ms")
                .setItems(labels.toArray(new String[0]),(d,i) -> {
                    switch (i) {
                        case 0:
                            try {
                                host.pickCaption(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                                        .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"));
                            } catch (android.content.ActivityNotFoundException e) { toast("找不到文件选择器"); }
                            break;
                        case 1: scan(false); break;
                        case 2:
                            prefs.edit().putBoolean("auto",!auto).apply();
                            if (!auto) scan(true); else off();
                            break;
                        case 3: off(); break;
                        case 4: choose("字号","size",new String[]{"14","18","22","26","30"},(size-14)/4,new int[]{14,18,22,26,30});break;
                        case 5: choose("颜色","color",names,prefs.getInt("color",0),null);break;
                        case 6: choose("位置","level",new String[]{"底部","上移","顶部"},prefs.getInt("level",0),null);break;
                        case 7: case 8: case 9:
                            offset=i==9 ? 0 : Math.min(60000,Math.max(-60000,offset+(i==7 ? -500 : 500)));
                            update(position);
                            menu();
                            break;
                        default:
                            VideoDirectory.Child file=files.get(i-10);
                            load(file.uri,file.name,true);
                    }
                }).setNegativeButton("完成",null).show());
    }
}
