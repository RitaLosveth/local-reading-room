package com.rita.pdftool;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.SystemClock;
import android.view.Window;
import android.view.WindowManager;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;

/** Only configuration is persistent. The two independent grants live in this process. */
final class Protection {
    static final String APP = "app", RECENTS = "recents", SCREEN = "secure", QUICK = "quick",
            COVERS = "covers", DELAY = "delay";
    static final int[] SECONDS = {0, 15, 60, 300, 900};
    static final String[] LABELS = {"立即", "15 秒", "1 分钟", "5 分钟", "15 分钟"};
    static final PrivacyScope.Session session = new PrivacyScope.Session();
    private static SharedPreferences settings;
    private static final Set<ProtectedActivity> activities =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());

    static void init(ProtectedActivity screen) {
        if (settings == null) {
            settings = screen.getSharedPreferences("local_protection", Context.MODE_PRIVATE);
            PrivacyScope.current = new PrivacyScope(settings.getStringSet("roots",
                    java.util.Collections.emptySet()), false, on(COVERS));
        }
        activities.add(screen);
        screen.updateProtection();
    }

    static boolean on(String key) { return settings != null && settings.getBoolean(key, false); }
    static boolean locked() { return on(APP) && !session.appVerified; }
    static boolean sensitive() { return on(APP) || PrivacyScope.current.unlocked; }

    static int delay() {
        int index = settings.getInt(DELAY, 0);
        return index >= 0 && index < SECONDS.length ? index : 0;
    }

    static void delay(int index) { settings.edit().putInt(DELAY, index).apply(); }

    static void set(String key, boolean value) {
        settings.edit().putBoolean(key, value).apply();
        if (APP.equals(key)) session.appVerified = value;
        if (COVERS.equals(key)) {
            PrivacyScope scope = PrivacyScope.current;
            PrivacyScope.current = new PrivacyScope(scope.roots, scope.unlocked, value);
            VideoThumbnails.invalidateFolderCovers();
        }
        refreshWindows();
    }

    static void secure(Window window, boolean covered) {
        boolean mask = sensitive() || on(RECENTS);
        int secure = WindowManager.LayoutParams.FLAG_SECURE;
        if (on(SCREEN) || covered || (mask && Build.VERSION.SDK_INT < 33)) window.addFlags(secure);
        else window.clearFlags(secure);
    }

    static void apply(Activity a, boolean covered) {
        if (Build.VERSION.SDK_INT >= 33) a.setRecentsScreenshotEnabled(!sensitive() && !on(RECENTS));
        secure(a.getWindow(), covered);
    }

    private static void refreshWindows() {
        for (ProtectedActivity a : activities) if (!a.isDestroyed()) a.updateProtection();
    }

    static void expire() {
        if (session.expire(SystemClock.elapsedRealtime(), SECONDS[delay()] * 1000L)) lockFolders();
    }

    static void lockFolders() {
        if (PrivacyScope.current.unlocked) change(PrivacyScope.current.roots, false);
    }

    static void unlockFolders() {
        if (PrivacyScope.current.locked) change(PrivacyScope.current.roots, true);
    }

    static void saveRoots(Context context, Collection<String> roots) {
        settings.edit().putStringSet("roots", new HashSet<>(roots)).apply();
        change(roots, false);
        stopMedia(context);
    }

    private static void change(Collection<String> roots, boolean unlocked) {
        PrivacyScope.current = new PrivacyScope(roots, unlocked, on(COVERS));
        // Reject callbacks from the previous scan as well as its in-memory lists.
        ScanCache.visibilityChanged();
        HomeView.clearCache();
        ComicView.dropRootCache();
        NovelView.dropRootCache();
        VideoThumbnails.invalidateFolderCovers();
        refreshWindows();
    }

    static void stopMedia(Context context) {
        NovelSpeechService.stopReading();
        context.stopService(new Intent(context, VideoListeningService.class));
    }

    static void quickHome(Activity a) {
        session.appVerified = false;
        lockFolders();
        stopMedia(a);
        a.startActivity(new Intent(a, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
    }
}
