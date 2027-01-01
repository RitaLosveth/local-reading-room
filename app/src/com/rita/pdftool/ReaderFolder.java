package com.rita.pdftool;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.File;

/** Scope the opt-in defaults to the parent and media type. A folder never inherits from ancestors. */
final class ReaderFolder {
    private final SharedPreferences prefs;
    private final String key;
    final boolean available;

    ReaderFolder(Context context, String path, int kind) {
        prefs = context.getSharedPreferences("reader_folders", 0);
        String parent = path == null ? null : new File(path).getParent();
        available = parent != null && !Prefs.isTransientPath(path);
        key = available ? kind + "." + Prefs.keyOf(parent) : "";
    }

    boolean enabled() { return available && prefs.contains(key); }
    boolean vertical(boolean fallback) { return enabled() ? prefs.getBoolean(key, fallback) : fallback; }
    boolean rtl(boolean fallback) { return enabled() ? prefs.getBoolean(key+".rtl", fallback) : fallback; }
    boolean crop(boolean fallback) { return enabled() ? prefs.getBoolean(key+".crop", fallback) : fallback; }
    float scale() { return enabled() ? Math.max(.5f, Math.min(6f, prefs.getFloat(key+".scale", 1f))) : 1f; }

    void save(boolean vertical, boolean rtl, boolean crop, float scale) {
        if (available) prefs.edit().putBoolean(key, vertical).putBoolean(key+".rtl", rtl)
                .putBoolean(key+".crop", crop).putFloat(key+".scale", scale).apply();
    }
    void clear() {
        if (available) prefs.edit().remove(key).remove(key+".rtl").remove(key+".crop").remove(key+".scale").apply();
    }
}
