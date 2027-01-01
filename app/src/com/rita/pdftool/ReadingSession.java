package com.rita.pdftool;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;
import java.util.List;

/** Session state travels with the open reader, never through a process-wide mutable flag. */
final class ReadingSession {
    static final String ACTION = "临时打开";
    static final String EXTRA = "com.rita.pdftool.temporary";
    private final Activity host;
    boolean temporary;

    static boolean defaultMode(Context context) {
        return context.getSharedPreferences("reading_session", 0).getBoolean(EXTRA, false);
    }
    static void setDefault(Context context, boolean value) {
        context.getSharedPreferences("reading_session", 0).edit().putBoolean(EXTRA, value).apply();
    }
    static void preview(Context host, String path, boolean novel) {
        host.startActivity(new Intent(host, novel ? NovelActivity.class : PdfActivity.class)
                .putExtra("path", path).putExtra(EXTRA, true));
    }
    ReadingSession(Activity host, Bundle saved) {
        this.host = host;
        temporary = saved != null && saved.containsKey(EXTRA) ? saved.getBoolean(EXTRA)
                : host.getIntent().getBooleanExtra(EXTRA, defaultMode(host));
        if (temporary && saved == null) Toast.makeText(host, "临时打开 · 不更新进度和最近记录",
                Toast.LENGTH_SHORT).show();
    }
    void save(Bundle bundle) { bundle.putBoolean(EXTRA, temporary); }
    String label(String title) { return temporary ? "临时 · " + title : title; }
    void menu(List<String> labels, List<Runnable> actions, Runnable commit) {
        if (!temporary) return;
        labels.add("保存本次进度并正常记录");
        actions.add(() -> {
            temporary = false;
            host.getIntent().putExtra(EXTRA, false);
            commit.run();
        });
    }
}
