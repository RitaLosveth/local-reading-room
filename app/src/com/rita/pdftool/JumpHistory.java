package com.rita.pdftool;

import android.app.Activity;
import android.content.Context;
import android.net.Uri;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Store only numeric anchors. File names never appear in this store. */
final class JumpHistory {
    private static final String BOOKS = "book_jumps", VIDEOS = "video_jumps";
    private final Activity host;
    private TextView undo;

    JumpHistory(Activity host) { this.host = host; }

    static void clear(Context c, boolean video) {
        c.getSharedPreferences(video ? VIDEOS : BOOKS, 0).edit().clear().apply();
    }

    void dismiss() {
        if (undo != null && undo.getParent() instanceof ViewGroup)
            ((ViewGroup) undo.getParent()).removeView(undo);
        undo = null;
    }

    void remember(String id, boolean video, JumpPoint point, Consumer<JumpPoint> restore) {
        if (point == null || id == null) return;
        android.content.SharedPreferences prefs = host.getSharedPreferences(video ? VIDEOS : BOOKS, 0);
        String key = Prefs.keyOf(id);
        prefs.edit().putString(key, JumpPoint.prepend(prefs.getString(key, ""), point)).apply();
        dismiss();
        if (restore == null) return;
        FrameLayout root = host.findViewById(android.R.id.content);
        if (root == null) return;
        TextView hint = Ui.text(host, "返回 " + label(point, video), 14, Palette.onPrimary(host));
        hint.setBackground(Ui.touch(host, Palette.primary(host), Palette.press(host), 22));
        hint.setGravity(Gravity.CENTER);
        int margin = Ui.dp(host, 16);
        hint.setPadding(margin, 0, margin, 0);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, Ui.dp(host, 48), Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM);
        lp.bottomMargin = Math.min(Ui.dp(host, 154), root.getHeight() / 3);
        hint.setOnClickListener(v -> { dismiss(); restore.accept(point); });
        undo = hint;
        root.addView(hint, lp);
        hint.postDelayed(() -> { if (undo == hint) dismiss(); }, 5000);
    }

    private static String label(JumpPoint p, boolean video) {
        if (video) return p.done ? "已看完" : VideoHistory.time(p.index);
        return "第 " + (p.index + 1) + (p.raw >= 0 ? " 章" : " 页")
                + (p.done ? " · 已读完" : " · " + Math.round(p.fraction * 100) + "%");
    }

    void menu(List<String> labels, List<Runnable> actions, String id, boolean video, Consumer<JumpPoint> restore) {
        if (id == null) return;
        String key = Prefs.keyOf(id);
        android.content.SharedPreferences prefs = host.getSharedPreferences(video ? VIDEOS : BOOKS, 0);
        List<JumpPoint> points = JumpPoint.list(prefs.getString(key, ""));
        if (points.isEmpty()) return;
        labels.add("最近跳转位置（" + points.size() + "）");
        actions.add(() -> {
            List<String> titles = new ArrayList<>();
            for (JumpPoint p : points) titles.add(label(p, video));
            AppDialogs.builder(host).setTitle("返回跳转前的位置").setItems(titles.toArray(new String[0]),
                    (d,i) -> { dismiss(); restore.accept(points.get(i)); })
                    .setNeutralButton("清除此列表", (d,i) -> { dismiss(); prefs.edit().remove(key).apply(); })
                    .setNegativeButton("取消", null).show();
        });
    }

    static boolean isChange(String action) {
        return action.equals("标为已读") || action.equals("标为在读") || action.equals("取消已读标记")
                || action.equals("重置为未读") || action.equals("标为已看完")
                || action.equals("标为在看") || action.equals("重置为未看");
    }

    static void beforeMark(MainActivity host, String path) {
        Prefs.Progress old = Prefs.getProgress(path);
        Prefs.NovelPosition novel = Util.isNovelName(path) ? Prefs.getNovelPosition(path) : null;
        boolean read = Prefs.isRead(path);
        host.showUndo("已调整阅读状态", () -> {
            if (!new java.io.File(path).exists()) { host.toast("原文件已移走"); return; }
            if (novel != null) Prefs.setNovelPosition(path, old, novel);
            else if (old == null) Prefs.removeProgress(path);
            else Prefs.setProgress(path, old.page, old.total, old.ratio);
            if (read) Prefs.markRead(path); else Prefs.unmarkRead(path);
            host.refreshReadingRoom();
        });
    }

    static void beforeMark(MainActivity host, Uri uri) {
        VideoHistory history = new VideoHistory(host);
        VideoHistory.Entry old = history.progressOf(uri);
        host.showUndo("已调整观看状态", () -> {
            if (old == null) history.resetProgress(uri); else history.save(old);
            host.refreshReadingRoom();
        });
    }
}
