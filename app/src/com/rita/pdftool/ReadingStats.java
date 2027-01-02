package com.rita.pdftool;

import android.content.Context;
import android.content.SharedPreferences;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Map;

final class ReadingStats {
    private static SharedPreferences store(Context c) {
        return c.getSharedPreferences("reading_stats_v1",0);
    }
    static void loadPace(Context c, NovelAnalysis.Pace pace) {
        pace.chars = store(c).getLong("pace_chars", 0L);
        pace.millis = store(c).getLong("pace_ms", 0L);
    }
    static void savePace(Context c, NovelAnalysis.Pace pace) {
        store(c).edit().putLong("pace_chars", pace.chars).putLong("pace_ms", pace.millis).apply();
    }

    static boolean enabled(Context c) {
        return c.getSharedPreferences("reading_session",0).getBoolean("stats", true);
    }
    static void enable(Context c, boolean enabled) {
        c.getSharedPreferences("reading_session",0).edit().putBoolean("stats", enabled).apply();
    }
    static long today(Context c) {
        return Prefs.getTodaySeconds() + store(c).getLong("x3" + Prefs.todayKey(), 0);
    }

    static void clear(Context c) { store(c).edit().clear().apply(); }

    static void clearHistory(Context c, boolean video) {
        SharedPreferences prefs = store(c);
        SharedPreferences.Editor edit = prefs.edit();
        if (!video) edit.remove("pace_chars").remove("pace_ms");
        for (String key : prefs.getAll().keySet()) {
            if (key.length() > 1 && "tfndxl".indexOf(key.charAt(0)) >= 0
                    && (key.charAt(1) == '3') == video) edit.remove(key);
        }
        edit.apply();
    }

    static void record(Context c, int kind, String path, String label, long start, long seconds, boolean done) {
        if (!enabled(c) || path == null || Prefs.isTransientPath(path)) return;
        long span = Math.min(12*3600L, Math.max(seconds,0L));
        SharedPreferences p = store(c);
        String id = kind + "." + Prefs.keyOf(path);
        SharedPreferences.Editor edit = p.edit();
        if (span > 0) {
            edit.putLong("t"+kind, p.getLong("t"+kind,0) + span);
            edit.putLong("f"+id, p.getLong("f"+id,0) + span);
            edit.putString("n"+id,label == null ? "" : label);
            edit.putLong("l"+kind,System.currentTimeMillis());
            if (kind == 3) {
                String day = "x3" + Prefs.dayKey(start);
                edit.putLong(day, Math.min(86400, p.getLong(day, 0) + span));
                Calendar cutoff = Calendar.getInstance();
                cutoff.add(Calendar.DATE, 1 - Prefs.KEEP_DAYS);
                String oldest = "x3" + Prefs.dayKey(cutoff.getTimeInMillis());
                if (!p.contains(day)) for (String key : p.getAll().keySet()) {
                    if (key.startsWith("x3") && key.compareTo(oldest) < 0) edit.remove(key);
                }
            } else Prefs.addReadingSpan(start, span);
        }
        if (done) edit.putBoolean("d"+id, true);
        edit.apply();
    }
    private static String duration(long sec) {
        return sec < 60 ? sec + " 秒" : Prefs.formatDuration(sec);
    }
    private static long sum(long[] days, int count) {
        long result = 0;
        for (int i = 0; i<Math.min(days.length,count); i++) result += days[i];
        return result;
    }
    static void show(MainActivity host) {
        // Old day totals and hashes cannot be split by folder. Do not infer a public subtotal.
        if (PrivacyScope.current.locked) { host.promptPrivateFolders(true); return; }
        PrivacyScope scope = PrivacyScope.current;
        boolean recording = enabled(host);
        new Thread(() -> {
            Calendar calendar = Calendar.getInstance();
            int week = (calendar.get(Calendar.DAY_OF_WEEK) + 5) % 7 + 1;
            long[] days = Prefs.getRecentDaysSeconds(366);
            long total = 0;
            SharedPreferences p = store(host);
            Map<String,?> all = p.getAll();
            List<String> files = new ArrayList<>();
            int[] completed = new int[4];
            for (String key : all.keySet()) {
                if (key.startsWith("f") && all.get(key) instanceof Long) files.add(key);
                if (key.startsWith("d") && key.length()>2 && key.charAt(1)>='0' && key.charAt(1)<='3')
                    completed[key.charAt(1)-'0']++;
            }
            files.sort((a,b) -> Long.compare((Long)all.get(b),(Long)all.get(a)));
            for (int i=0;i<4;i++) total += p.getLong("t"+i,0);
            Calendar date = (Calendar) calendar.clone();
            for (int i=0; i<days.length; i++) {
                days[i] += p.getLong("x3"+Prefs.dayKey(date.getTimeInMillis()),0);
                date.add(Calendar.DATE,-1);
            }
            long last = 0;
            for (int i=0; i<4; i++) last = Math.max(last, p.getLong("l"+i,0));
            int streak = 0;
            while (streak < days.length && days[streak]>0) streak++;
            StringBuilder text = new StringBuilder();
            if (!recording) text.append("已暂停统计\n\n");
            text.append("今天  ").append(duration(days[0])).append("    本周  ").append(duration(sum(days,week)))
                .append("\n本月  ").append(duration(sum(days,calendar.get(Calendar.DAY_OF_MONTH))))
                .append("    今年  ").append(duration(sum(days,calendar.get(Calendar.DAY_OF_YEAR))))
                .append("\n连续 ").append(streak).append(" 天");
            if (last > 0) text.append("\n最后记录  ").append(android.text.format.DateFormat.format("yyyy-MM-dd HH:mm",last));
            text.append("\n\n各板块用时与完成数量\n");
            for (int i=0;i<4;i++) {
                long time=p.getLong("t"+i,0);
                text.append("\n").append(LibraryInventory.TYPES[i]).append("    ").append(duration(time))
                        .append("   ").append(total==0 ? 0 : Math.round(time*100d/total)).append("%   完成 ").append(completed[i]);
            }
            text.append("\n\n最近 30 天 · 当日用时\n");
            for (int i=0;i<30;i++) {
                text.append(android.text.format.DateFormat.format("MM/dd",calendar.getTimeInMillis()))
                        .append("  ").append(days[i]==0 ? "—" : duration(days[i])).append(i%2==1 ? "\n" : "       ");
                calendar.add(Calendar.DAY_OF_MONTH,-1);
            }
            text.append("\n用时排行\n");
            for (int i=0;i<Math.min(10,files.size());i++) {
                String key = files.get(i);
                text.append("\n").append(i+1).append(".  ").append(p.getString("n"+key.substring(1),""))
                        .append(" · ").append(duration((Long) all.get(key)));
            }
            text.append("\n\n日历沿用已有记录，按板块、观看用时和排行从本版开始。完成数按文件去重，仅计正常阅读或播放会话，临时模式不计入。");
            host.runOnUiThread(() -> {
                if (host.isFinishing() || host.isDestroyed() || scope != PrivacyScope.current) return;
                ScrollView scroll = new ScrollView(host);
                TextView detail = Ui.text(host, text.toString(), 14, Palette.textMain(host));
                int pad=Ui.dp(host,20);
                detail.setPadding(pad,pad/2,pad,pad);
                detail.setLineSpacing(Ui.dp(host,4),1f);
                scroll.addView(detail);
                AppDialogs.builder(host).setTitle("阅读与观看统计").setView(scroll)
                        .setPositiveButton("完成",null).show();
            });
        },"reading-stats").start();
    }
}
