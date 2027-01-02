package com.rita.pdftool;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import java.io.File;
import java.io.IOException;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;

/** 每本书只保存追加检测所需的摘要、原始章号和用户主动选择的净化选项。 */
final class NovelTxtSupport {
    private final SharedPreferences store;
    private final String key;
    private boolean remember;
    private int mask;
    private int added;
    private int oldRow = -1;
    private int oldChapter = -1;
    private int oldCount;
    private boolean sameFile;
    private Thread work;

    NovelTxtSupport(Context host, String path, boolean temporary) {
        store = host.getSharedPreferences("novel_txt_v1", Context.MODE_PRIVATE);
        key = Util.shortHash(path) + ".";
        remember = !temporary && !Prefs.isTransientPath(path);
        mask = remember ? store.getInt(key + "mask", 0) : 0;
    }

    NovelSource load(File file, TxtNovelSource.Encoding encoding,
                     NovelChapterRules.Compiled rules) throws IOException {
        if (!NovelSource.isTxt(file.getName()) || (encoding == TxtNovelSource.Encoding.AUTO && zip(file)))
            return NovelSource.open(file, Prefs.appContext().getCacheDir(), encoding, rules);
        int length = remember ? store.getInt(key + "size", 0) : 0;
        String digest = remember ? store.getString(key + "sum", "") : "";
        TxtNovelSource raw = new TxtNovelSource(file, encoding, rules, length, digest);
        sameFile = raw.appended || raw.fingerprint.equals(digest);
        if (sameFile) {
            oldRow = store.getInt(key + "row", -1);
            oldChapter = store.getInt(key + "chapter", -1);
            oldCount = store.getInt(key + "visible", -1);
        }
        if (raw.appended) {
            int before = store.getInt(key + "count", 0);
            if (before > 0 && store.getInt(key + "rules", 0) == rulesId(encoding))
                added = Math.max(0, raw.chapterCount() - before);
        }
        return mask == 0 ? raw : new NovelCleanup(raw, mask).result;
    }

    private static boolean zip(File file) {
        byte[] head = NovelSource.readHead(file, 2);
        return head.length == 2 && head[0] == 'P' && head[1] == 'K';
    }

    private static int rulesId(TxtNovelSource.Encoding encoding) {
        return (encoding.name() + ":" + Prefs.getNovelTxtChapterRules()).hashCode();
    }

    int restore(TxtNovelSource txt, Prefs.NovelPosition saved, int fallback) {
        if (sameFile && saved != null && oldRow >= 0 && oldChapter == saved.chapter
                && oldCount == saved.chapters && fallback == saved.chapter)
            return txt.chapterForRow(oldRow);
        return fallback;
    }

    void opened(NovelActivity host, TxtNovelSource txt, TxtNovelSource.Encoding encoding) {
        if (!remember) return;
        store.edit().putInt(key + "size", txt.byteCount).putString(key + "sum", txt.fingerprint)
                .putInt(key + "count", txt.original().chapterCount())
                .putInt(key + "rules", rulesId(encoding)).apply();
        if (txt.appended) host.toast(added > 0 ? "TXT 新增 " + added + " 章，已保留阅读位置"
                : "TXT 已追加正文，已保留阅读位置");
    }

    void startRecording(NovelActivity host, TxtNovelSource txt, TxtNovelSource.Encoding encoding) {
        remember = true;
        setMask(mask);
        opened(host, txt, encoding);
    }

    void save(TxtNovelSource txt, int chapter) {
        if (!remember) return;
        int raw = txt.sourceRow(chapter);
        if (raw == oldRow && oldChapter == chapter && oldCount == txt.chapterCount()) return;
        oldRow = raw;
        oldChapter = chapter;
        oldCount = txt.chapterCount();
        store.edit().putInt(key + "row", raw).putInt(key + "chapter", chapter)
                .putInt(key + "visible", oldCount).apply();
    }

    void cancel() {
        if (work != null) work.interrupt();
        work = null;
    }

    void options(NovelActivity host, TxtNovelSource book, Consumer<TxtNovelSource> apply) {
        int[] selection = {mask == 0 ? NovelCleanup.ALL : mask};
        boolean[] selected = new boolean[3];
        for (int i = 0; i < 3; i++) selected[i] = (selection[0] & (1 << i)) != 0;
        AlertDialog.Builder builder = AppDialogs.builder(host)
                .setTitle(mask == 0 ? "智能净化 · 未开启" : "智能净化 · 本书已开启")
                .setMultiChoiceItems(new String[]{"隐藏正文相同的重复章节", "隐藏章内重复段落", "隐藏章末推广"},
                        selected, (d, i, on) -> {
                            if (on) selection[0] |= 1 << i; else selection[0] &= ~(1 << i);
                        })
                .setNegativeButton("取消", null)
                .setPositiveButton("预览", (d, w) -> {
                    if (selection[0] == 0) { host.toast("请至少选一项"); return; }
                    preview(host, book, selection[0], apply);
                });
        if (mask != 0) builder.setNeutralButton("关闭净化", (d, w) -> {
            setMask(0);
            apply.accept(book.original());
        });
        builder.show();
    }

    private void setMask(int value) {
        mask = value;
        if (remember) store.edit().putInt(key + "mask", value).apply();
    }

    private void preview(NovelActivity host, TxtNovelSource book, int flags, Consumer<TxtNovelSource> apply) {
        cancel();
        AlertDialog pending = AppDialogs.builder(host).setTitle("正在检查本书")
                .setMessage("仅预览，不会修改原文件。").setNegativeButton("取消", null).show();
        work = new Thread(() -> {
            try {
                NovelCleanup clean = new NovelCleanup(book, flags);
                host.runOnUiThread(() -> {
                    if (!pending.isShowing() || host.isFinishing() || host.isDestroyed()) return;
                    pending.dismiss();
                    AppDialogs.builder(host).setTitle("净化预览").setMessage(clean.preview())
                            .setNegativeButton("取消", null)
                            .setNeutralButton("重新选择", (d, w) -> options(host, book, apply))
                            .setPositiveButton("仅应用到本书", (d, w) -> {
                                setMask(flags);
                                apply.accept(clean.result);
                            }).show();
                });
            } catch (CancellationException ignored) {
            } catch (RuntimeException | OutOfMemoryError e) {
                host.runOnUiThread(() -> {
                    if (pending.isShowing()) { pending.dismiss(); host.toast("无法预览，请稍后重试"); }
                });
            }
        }, "novel-preview");
        pending.setOnDismissListener(d -> cancel());
        work.start();
    }
}
