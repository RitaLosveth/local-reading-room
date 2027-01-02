package com.rita.pdftool;

import android.app.Dialog;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Full-screen static page reader. Only the render worker owns its engine. */
final class SpreadReader {
    private static final String[] MODES = {"横屏双页，竖屏单页", "始终单页", "宽页左右切割"};
    private static final String[] TRIM = {"不裁边", "裁白边", "裁黑边"};
    private final PdfActivity host;
    private final String path, key;
    private final SharedPreferences prefs;
    private final int total, initial;
    private final boolean rtl;
    private final Dialog dialog;
    private final ReaderImageViewer.ZoomImage image;
    private final LinearLayout bar;
    private final TextView label;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> new Thread(r,"spread-render"));
    private PdfEngine engine;
    private volatile int generation;
    private int mode, degrees, trim;
    private boolean cover, landscape, second, loading;
    private int anchor, displayed;
    private PageChoices.Group group;
    private Spread picture;

    SpreadReader(PdfActivity host) {
        this.host = host;
        path = host.path;
        key = Prefs.keyOf(path);
        prefs = PageTools.prefs(host);
        total = host.pdfView.getPageCount();
        initial = anchor = displayed = host.pdfView.getCurrentPage();
        rtl = host.pdfView.isRtlPage();
        mode = prefs.getInt("layout."+key, PageChoices.LANDSCAPE);
        cover = prefs.getBoolean("solo."+key, true);
        degrees = prefs.getInt("angle."+key, 0);
        trim = prefs.getInt("trim."+key, 0);
        dialog = new Dialog(host, R.style.AppViewer_Image);
        ProtectedActivity.protectDialog(host, dialog);
        image = new ReaderImageViewer.ZoomImage(host);
        bar = new LinearLayout(host);
        label = Ui.text(host, "读取中…", 13, Color.WHITE);
    }

    void show() {
        if (!path.equals(host.path) || host.spread != null || total < 1) return;
        host.spread = this;
        host.pdfView.setAnimationPaused(true);
        LinearLayout root = new LinearLayout(host);
        root.setOrientation(LinearLayout.VERTICAL);
        root.addView(image, new LinearLayout.LayoutParams(-1,0,1f));
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackground(AppDialogs.frost(host,true,0));
        button("关闭", dialog::dismiss);
        button(rtl ? "下页" : "上页", () -> turn(rtl));
        label.setGravity(Gravity.CENTER);
        label.setPadding(0,Ui.dp(host,4),0,Ui.dp(host,4));
        bar.addView(label, new LinearLayout.LayoutParams(0,-2,1f));
        button(rtl ? "上页" : "下页", () -> turn(!rtl));
        button("排版", this::settings);
        root.addView(bar, new LinearLayout.LayoutParams(-1,-2));
        image.setOnSingleTap(() -> bar.setVisibility(bar.getVisibility()==View.VISIBLE ? View.GONE : View.VISIBLE));
        image.setOnSwipe(left -> turn(left != rtl));
        root.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob) -> {
            boolean wide = r-l > b-t;
            if (r>l && b>t && (group==null || landscape!=wide)) {
                landscape = wide;
                load();
            }
        });
        dialog.setOnDismissListener(d -> close());
        dialog.setContentView(root);
        AppDialogs.styleViewer(dialog.getWindow(),host,true);
        dialog.show();
        dialog.getWindow().setLayout(-1,-1);
    }

    private void button(String text,Runnable action) {
        TextView view = Ui.text(host,text,14,Color.WHITE);
        view.setMinWidth(Ui.dp(host,52));
        view.setMinHeight(Ui.dp(host,48));
        view.setGravity(Gravity.CENTER);
        view.setBackground(Ui.touch(host,Color.TRANSPARENT,0x30ffffff,18));
        view.setOnClickListener(v -> action.run());
        bar.addView(view);
    }

    private void settings() {
        String[] labels = {MODES[mode], "双页时封面独页 · "+(cover ? "开" : "关"),
                "顺时针旋转 90° · 当前 "+degrees+"°", TRIM[trim], "恢复默认排版"};
        AppDialogs.builder(host).setTitle(host.canSavePageOptions() ? "排版 · 本书记忆" : "排版 · 仅本次")
                .setItems(labels,(d,i) -> {
                    if (i==0 || i==3) {
                        AppDialogs.builder(host).setTitle(i==0 ? "阅读方式" : "裁切边缘")
                                .setSingleChoiceItems(i==0 ? MODES : TRIM,i==0 ? mode : trim,(choice,n) -> {
                                    choice.dismiss();
                                    if (i==0) mode=n; else trim=n;
                                    apply();
                                }).setNegativeButton("取消",null).show();
                        return;
                    }
                    if (i==1) cover=!cover;
                    if (i==2) degrees=(degrees+90)%360;
                    if (i==4) { mode=PageChoices.LANDSCAPE; degrees=trim=0; cover=true; }
                    apply();
                }).setNegativeButton("返回阅读",null).show();
    }

    private void apply() {
        if (host.canSavePageOptions()) {
            prefs.edit().putInt("layout."+key,mode).putInt("angle."+key,degrees)
                    .putBoolean("solo."+key,cover).putInt("trim."+key,trim).apply();
        }
        second=false;
        load();
    }

    private void turn(boolean forward) {
        if (group==null || !dialog.isShowing()) return;
        if (loading && mode==PageChoices.SPLIT) return;
        if (picture!=null && picture.split && forward!=second) {
            second=forward;
            present(picture.pages);
            return;
        }
        int target=group.neighbor(forward);
        if (target<0 || target>=total) {
            host.toast(forward ? "已到最后一页" : "已到第一页");
            return;
        }
        PageChoices.Group next=new PageChoices.Group(target,total,mode,landscape,cover);
        anchor=forward && next.first+next.size==total ? total-1 : target;
        // A backwards turn enters a wide page at the second half.
        second=!forward;
        load();
    }

    private void load() {
        final int ticket=++generation;
        final PageChoices.Group requested=new PageChoices.Group(anchor,total,mode,landscape,cover);
        final int crop=trim;
        group=requested;
        loading=true;
        picture=null;
        image.setImage(null);
        label.setText("读取中…");
        label.setOnClickListener(null);
        worker.execute(() -> {
            if (ticket!=generation) return;
            try {
                if (engine==null) engine=PdfEngine.open(path);
                if (engine==null || engine.pageCount()!=total) throw new IOException();
                Sheet[] pages=new Sheet[requested.size];
                for (int i=0; i<pages.length; i++) {
                    if (ticket!=generation) return;
                    int index=requested.sourceAt(i,rtl);
                    Bitmap bm=PageTools.render(engine,index,4096,3600000/pages.length);
                    pages[i]=new Sheet(bm,crop);
                }
                host.runOnUiThread(() -> { if (current(ticket)) present(pages); });
            } catch (IOException | RuntimeException | OutOfMemoryError failure) {
                host.runOnUiThread(() -> {
                    if (!current(ticket)) return;
                    loading=false;
                    bar.setVisibility(View.VISIBLE);
                    label.setText("第 "+(requested.first+1)+" 页读取失败，点此重试");
                    label.setOnClickListener(v -> load());
                });
            }
        });
    }

    private boolean current(int ticket) {
        return ticket==generation && host.spread==this && dialog.isShowing()
                && !host.isDestroyed() && !host.isFinishing() && path.equals(host.path);
    }

    private void present(Sheet[] pages) {
        loading=false;
        picture=new Spread(pages,degrees,mode==PageChoices.SPLIT,second,rtl);
        if (!picture.split) second=false;
        image.setImage(picture);
        String range=String.valueOf(group.first+1);
        if (group.size>1) range+="–"+(group.first+group.size);
        if (picture.split) range+=second!=rtl ? " 右" : " 左";
        String text=range+" / "+total;
        label.setText(text+"\n"+(mode==PageChoices.LANDSCAPE ? (landscape ? "横屏双页" : "竖屏单页") : MODES[mode]));
        image.setContentDescription("第 "+text+" 页，轻点切换工具栏，左右滑动翻页，双击或双指缩放");
        displayed=anchor;
        host.savePosition();
    }

    // Failed and superseded renders never move the resume position.
    int resumePage() { return displayed==initial ? -1 : displayed; }

    void dismiss() { dialog.dismiss(); }

    private void close() {
        ++generation;
        worker.execute(() -> { if (engine!=null) engine.close(); });
        worker.shutdown();
        if (host.spread!=this) return;
        host.spread=null;
        if (host.isFinishing() || host.isDestroyed() || !path.equals(host.path)) return;
        host.pdfView.setAnimationPaused(false);
        if (displayed!=initial) host.jumpWithReturn(displayed);
        host.savePosition();
    }

    private static final class Sheet {
        final Bitmap bitmap;
        final Rect source;
        Sheet(Bitmap bm,int trim) {
            bitmap=bm;
            AutoCrop.Rect r=trim==0 ? null : AutoCrop.detect(bm,trim==2);
            source=r==null ? new Rect(0,0,bm.getWidth(),bm.getHeight()) : new Rect(r.left,r.top,r.right,r.bottom);
        }
    }

    /** Normalize both heights, then clip in screen order. No rotated or combined bitmap copies. */
    private static final class Spread extends Drawable {
        private static final int HEIGHT=2048;
        final Sheet[] pages;
        final boolean split;
        private final int angle;
        private final PageChoices.Slice[] slices;
        private final Paint paint=new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Rect target=new Rect();
        private int width;
        Spread(Sheet[] pages,int angle,boolean allowSplit,boolean second,boolean rtl) {
            this.pages=pages;
            this.angle=angle;
            slices=new PageChoices.Slice[pages.length];
            for (int i=0;i<pages.length;i++) {
                Rect src=pages[i].source;
                slices[i]=new PageChoices.Slice(src.width(),src.height(),angle,allowSplit,second,rtl);
                width+=scaledWidth(slices[i]);
            }
            split=slices[0].split;
        }
        private int scaledWidth(PageChoices.Slice s) { return Math.max(1,Math.round(HEIGHT*(float)s.width/s.height)); }
        @Override public int getIntrinsicHeight() { return HEIGHT; }
        @Override public int getIntrinsicWidth() { return width; }
        @Override public void draw(Canvas canvas) {
            int x=0;
            for (int i=0;i<pages.length;i++) {
                Sheet sheet=pages[i];
                PageChoices.Slice slice=slices[i];
                int w=scaledWidth(slice);
                int save=canvas.save();
                canvas.clipRect(x,0,x+w,HEIGHT);
                canvas.translate(x,0);
                canvas.scale((float)w/slice.width,(float)HEIGHT/slice.height);
                canvas.translate(-slice.left,0);
                int sw=sheet.source.width(), sh=sheet.source.height();
                if (angle==90) canvas.translate(sh,0);
                if (angle==180) canvas.translate(sw,sh);
                if (angle==270) canvas.translate(0,sw);
                canvas.rotate(angle);
                target.set(0,0,sw,sh);
                canvas.drawBitmap(sheet.bitmap,sheet.source,target,paint);
                canvas.restoreToCount(save);
                x+=w;
            }
        }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
        @Override public int getOpacity() { return PixelFormat.OPAQUE; }
    }
}
