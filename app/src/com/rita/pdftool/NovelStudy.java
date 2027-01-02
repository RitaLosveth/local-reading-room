package com.rita.pdftool;

import android.app.AlertDialog;
import android.os.SystemClock;

import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BiConsumer;

/** 阅读器生命周期内的字数索引、速度采样和按章检索。 */
final class NovelStudy {
    private final NovelActivity host;
    private final NovelTextView view;
    private final NovelAnalysis.Pace pace = new NovelAnalysis.Pace();
    private NovelSource source;
    private NovelAnalysis index;
    private Thread counting, searching;
    private boolean temporary;
    private String error;
    private AlertDialog waiting;
    private Runnable afterCount;

    NovelStudy(NovelActivity host, NovelTextView view) {
        this.host = host;
        this.view = view;
    }

    void bind(NovelSource book, boolean temp) {
        close();
        source = book;
        temporary = temp;
        error = null;
        ReadingStats.loadPace(host, pace);
        counting = new Thread(() -> {
            Thread worker = Thread.currentThread();
            try {
                NovelAnalysis data = new NovelAnalysis(book);
                host.runOnUiThread(() -> {
                    if (counting != worker) return;
                    index = data;
                    reset();
                    finishCount();
                });
            } catch (CancellationException ignored) {
            } catch (RuntimeException | OutOfMemoryError problem) {
                host.runOnUiThread(() -> {
                    if (counting != worker) return;
                    error = "字数计算失败，请重新打开本书";
                    finishCount();
                });
            }
        }, "novel-count");
        counting.start();
    }

    private void finishCount() {
        Runnable done = afterCount;
        if (waiting != null) waiting.dismiss();
        if (done != null && !host.isFinishing() && !host.isDestroyed()) done.run();
    }

    void close() {
        if (counting != null) counting.interrupt();
        if (searching != null) searching.interrupt();
        counting = searching = null;
        source = null;
        index = null;
        afterCount = null;
        if (waiting != null) waiting.dismiss();
        pace.reset();
    }

    void reset() { pace.reset(); }

    private int position() {
        int ch = view.chapter();
        return index.position(ch, source.text(ch), view.currentChar());
    }

    void sample(boolean manual) {
        if (!manual || temporary || index == null || !ReadingStats.enabled(host)) {
            reset();
            return;
        }
        if (pace.observe(position(), SystemClock.elapsedRealtime())) ReadingStats.savePace(host, pace);
    }

    void summary(boolean finished, BiConsumer<Integer, Integer> jump) {
        if (source == null) return;
        if (index == null) {
            if (error != null) { host.toast(error); return; }
            afterCount = () -> summary(finished, jump);
            waiting = AppDialogs.builder(host).setTitle("正在统计全书字数")
                    .setMessage("可继续阅读，统计会在后台完成。").setNegativeButton("继续阅读", null).show();
            waiting.setOnDismissListener(d -> { waiting = null; afterCount = null; });
            return;
        }
        NovelSource book = source;
        NovelAnalysis data = index;
        int ch = view.chapter();
        int read = finished ? data.total() : position();
        int chapterRead = Math.min(data.chapter(ch), read - data.prefix[ch]);
        String text = "本章已读  " + chapterRead + " / " + data.chapter(ch) + " 字\n"
                + "全书已读  " + read + " / " + data.total() + " 字\n\n";
        if (temporary || !ReadingStats.enabled(host)) {
            text += temporary ? "临时阅读不采集速度。" : "阅读统计已关闭，未采集速度。";
        } else if (pace.speed() == 0) {
            text += "个人速度样本不足\n正常向前阅读累计 30 秒且至少 100 字后，可估算剩余时间。";
        } else {
            text += "个人速度  " + pace.speed() + " 字 / 分钟\n本章剩余  "
                    + pace.remaining(data.chapter(ch) - chapterRead) + "\n全书剩余  "
                    + pace.remaining(data.total() - read);
        }
        text += "\n\n字数按当前正文的文字和数字统计。已读按当前位置估算，包含跳过的内容。";
        AppDialogs.builder(host).setTitle("字数与剩余时间").setMessage(text)
                .setPositiveButton("知道了", null).setNeutralButton("各章字数", (d, w) -> {
                    if (book != source) return;
                    String[] rows = new String[book.chapterCount()];
                    for (int i = 0; i < rows.length; i++)
                        rows[i] = book.directoryTitle(i) + "  ·  " + data.chapter(i) + " 字";
                    AlertDialog list = AppDialogs.builder(host).setTitle("各章字数")
                            .setItems(rows, (dlg, i) -> { if (source == book) jump.accept(i, 0); })
                            .setNegativeButton("关闭", null).show();
                    list.getListView().setSelection(ch);
                }).show();
    }

    void keywords(BiConsumer<Integer, Integer> jump) {
        NovelSource book = source;
        ReaderSearch.ask(host, "角色或关键词", query -> {
            if (source != book) return;
            if (query.length() > 120) { host.toast("关键词最多 120 个字符"); return; }
            AlertDialog progress = AppDialogs.builder(host).setTitle("正在按章汇总")
                    .setMessage("在本书正文中查找「" + query + "」").setNegativeButton("取消", null).show();
            Thread task = new Thread(() -> {
                try {
                    List<NovelAnalysis.Match> hits = NovelAnalysis.find(book, query);
                    int count = 0;
                    String[] labels = new String[hits.size()];
                    for (int i = 0; i < hits.size(); i++) {
                        NovelAnalysis.Match hit = hits.get(i);
                        count += hit.count;
                        labels[i] = book.directoryTitle(hit.chapter) + "  ·  " + hit.count + " 次";
                    }
                    String heading = query + " · " + hits.size() + " 章 / " + count + " 次";
                    host.runOnUiThread(() -> {
                        if (!progress.isShowing() || book != source || host.isDestroyed() || host.isFinishing()) return;
                        progress.dismiss();
                        if (hits.isEmpty()) { host.toast("正文未找到「" + query + "」"); return; }
                        AppDialogs.builder(host).setTitle(heading).setItems(labels, (d, i) -> {
                            if (source != book) return;
                            NovelAnalysis.Match hit = hits.get(i);
                            String body = book.text(hit.chapter);
                            String[] rows = new String[hit.offsets.size()];
                            for (int j = 0; j < rows.length; j++)
                                rows[j] = NovelAnalysis.context(body, hit.offsets.get(j), query.length());
                            AppDialogs.builder(host).setTitle(labels[i] + (hit.count > rows.length ? "（前 100 条）" : ""))
                                    .setItems(rows, (dlg, j) -> {
                                        if (source == book) jump.accept(hit.chapter, hit.offsets.get(j));
                                    }).setNegativeButton("关闭", null).show();
                        }).setNegativeButton("关闭", null).show();
                    });
                } catch (CancellationException ignored) {
                } catch (RuntimeException | OutOfMemoryError ex) {
                    host.runOnUiThread(() -> {
                        if (progress.isShowing()) { progress.dismiss(); host.toast("汇总失败，请缩小关键词范围"); }
                    });
                }
            }, "novel-keywords");
            searching = task;
            progress.setOnDismissListener(d -> task.interrupt());
            task.start();
        });
    }
}
