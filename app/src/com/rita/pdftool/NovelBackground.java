package com.rita.pdftool;

import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Shader;
import android.net.Uri;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

/** 小说共用底图。只存经过缩小和重新编码的副本。 */
final class NovelBackground {
    private final NovelActivity host;
    private final NovelTextView view;
    private final SharedPreferences store;
    private final File file;
    private final Paint image = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint grain = new Paint();
    private final Rect crop = new Rect(), window = new Rect();
    private Bitmap photo;
    private int opacity, pattern, token;
    private static final String[] NAMES = {"无纹理", "细纸纹", "浅横线", "点阵"};

    NovelBackground(NovelActivity host, NovelTextView view) {
        this.host = host;
        this.view = view;
        view.backgroundArt = this;
        store = host.getSharedPreferences("novel_paper_v1", 0);
        file = new File(host.getFilesDir(), "novel-paper.jpg");
        opacity = Math.max(0, Math.min(65, store.getInt("opacity", 20)));
        texture(Math.max(0, Math.min(3, store.getInt("texture", 0))));
        if (file.isFile()) load(null, 0);
    }

    void close() { token++; view.backgroundArt = null; photo = null; }

    void draw(Canvas c, int w, int h, boolean dark) {
        if (w <= 0 || h <= 0) return;
        window.set(0, 0, w, h);
        if (photo != null && opacity > 0) {
            int x = photo.getWidth(), y = photo.getHeight();
            float scale = Math.min((float) x / w, (float) y / h);
            int dx = (x - Math.round(w * scale)) / 2, dy = (y - Math.round(h * scale)) / 2;
            crop.set(dx, dy, x - dx, y - dy);
            image.setAlpha(255 * opacity / 100);
            c.drawBitmap(photo, crop, window, image);
        }
        if (pattern != 0) {
            grain.setAlpha(dark ? 38 : 28);
            c.drawRect(window, grain);
        }
    }

    private void texture(int which) {
        pattern = which;
        grain.setShader(null);
        if (which == 0) return;
        int edge = Ui.dp(host, which == 1 ? 48 : which == 2 ? 26 : 12);
        Bitmap tile = Bitmap.createBitmap(edge, edge, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(tile);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0x99607280);
        if (which == 1) {
            java.util.Random noise = new java.util.Random(51);
            for (int i = 0; i < edge * edge / 3; i++) {
                p.setColor(noise.nextBoolean() ? 0x70ffffff : 0x50523a19);
                c.drawPoint(noise.nextInt(edge), noise.nextInt(edge), p);
            }
        } else if (which == 2) c.drawLine(0, edge - 1, edge, edge - 1, p);
        else c.drawCircle(edge / 2f, edge / 2f, Ui.dp(host, 0.9f), p);
        grain.setShader(new BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT));
    }

    void show(int request) {
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        int gap = Ui.dp(host, 20);
        box.setPadding(gap, gap / 2, gap, 0);
        TextView label = Ui.text(host, "", 14, Palette.textMain(host));
        SeekBar slider = new SeekBar(host);
        slider.setMax(65);
        slider.setProgress(opacity);
        Runnable refresh = () -> {
            label.setText("图片不透明度  " + opacity + "%");
            view.invalidate();
        };
        refresh.run();
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            private boolean dragging;
            public void onProgressChanged(SeekBar b, int v, boolean user) {
                if (user) {
                    opacity = v;
                    refresh.run();
                    if (!dragging) store.edit().putInt("opacity", opacity).apply();
                }
            }
            public void onStartTrackingTouch(SeekBar b) { dragging = true; }
            public void onStopTrackingTouch(SeekBar b) {
                dragging = false;
                store.edit().putInt("opacity", opacity).apply();
            }
        });
        box.addView(label);
        box.addView(slider, new LinearLayout.LayoutParams(-1, Ui.dp(host, 48)));
        TextView choice = Ui.text(host, "纹理   " + NAMES[pattern] + "  ›", 16, Palette.primary(host));
        choice.setGravity(android.view.Gravity.CENTER_VERTICAL);
        choice.setOnClickListener(v -> AppDialogs.builder(host).setTitle("纸张纹理")
                .setSingleChoiceItems(NAMES, pattern, (d, i) -> {
                    texture(i);
                    store.edit().putInt("texture", i).apply();
                    choice.setText("纹理   " + NAMES[i] + "  ›");
                    view.invalidate();
                    d.dismiss();
                }).show());
        box.addView(choice, new LinearLayout.LayoutParams(-1, Ui.dp(host, 52)));
        box.addView(Ui.text(host, "对所有小说生效。图片只保留本地副本，设为 0% 可隐藏图片。", 13, Palette.textSub(host)));
        AppDialogs.builder(host).setTitle("阅读背景与纹理").setView(box)
                .setNeutralButton(photo == null ? "导入图片" : "更换图片", (d, w) -> {
                    try {
                        host.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                                .addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), request);
                    } catch (android.content.ActivityNotFoundException e) { host.toast("系统文件选择器不可用"); }
                }).setNegativeButton("恢复纯色", (d, w) -> {
                    token++;
                    if (file.exists() && !file.delete()) { host.toast("无法移除背景副本"); return; }
                    photo = null;
                    texture(0);
                    opacity = 20;
                    store.edit().clear().apply();
                    view.invalidate();
                }).setPositiveButton("完成", null).show();
    }

    void load(Uri uri, int request) {
        int job = ++token;
        new Thread(() -> {
            File tmp = null;
            try {
                Bitmap bitmap;
                if (uri == null) bitmap = BitmapFactory.decodeFile(file.getPath());
                else {
                    BitmapFactory.Options opt = new BitmapFactory.Options();
                    opt.inJustDecodeBounds = true;
                    try (InputStream in = host.getContentResolver().openInputStream(uri)) {
                        BitmapFactory.decodeStream(in, null, opt);
                    }
                    if (opt.outWidth <= 0 || opt.outHeight <= 0 || Math.max(opt.outWidth, opt.outHeight) > 64000)
                        throw new IOException();
                    opt.inJustDecodeBounds = false;
                    opt.inSampleSize = 1;
                    while (Math.max(opt.outWidth, opt.outHeight) / opt.inSampleSize > 2048) opt.inSampleSize *= 2;
                    try (InputStream in = host.getContentResolver().openInputStream(uri)) {
                        bitmap = BitmapFactory.decodeStream(in, null, opt);
                    }
                }
                if (bitmap == null) throw new IOException();
                if (uri != null) {
                    tmp = File.createTempFile("paper", ".tmp", host.getFilesDir());
                    try (FileOutputStream out = new FileOutputStream(tmp)) {
                        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)) throw new IOException();
                    }
                }
                File imported = tmp;
                host.runOnUiThread(() -> {
                    if (job != token || host.isFinishing() || host.isDestroyed()) {
                        if (imported != null) imported.delete();
                        return;
                    }
                    if (imported != null && !imported.renameTo(file)) {
                        imported.delete();
                        host.toast("背景保存失败");
                        return;
                    }
                    photo = bitmap;
                    view.invalidate();
                    if (imported != null) {
                        if (opacity == 0) { opacity = 20; store.edit().putInt("opacity", opacity).apply(); }
                        show(request);
                    }
                });
            } catch (IOException | RuntimeException | OutOfMemoryError e) {
                if (tmp != null) tmp.delete();
                host.runOnUiThread(() -> {
                    if (job == token) host.toast("图片无法读取，请选择其他图片");
                });
            }
        }, "novel-paper").start();
    }
}
