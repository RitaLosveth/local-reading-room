package com.rita.pdftool;

import java.io.File;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.ArrayList;

/** Immutable snapshots shared by scanner, shelf and thumbnail threads. Never filter a write-back list. */
final class PrivacyScope {
    static volatile PrivacyScope current = new PrivacyScope(Collections.emptyList(), false, false);

    final List<String> roots;
    final boolean unlocked;
    final boolean concealCovers;
    final boolean locked;

    PrivacyScope(Collection<String> roots, boolean unlocked, boolean concealCovers) {
        this.roots = Collections.unmodifiableList(new ArrayList<>(roots));
        this.unlocked = unlocked && !roots.isEmpty();
        this.locked = !this.unlocked && !roots.isEmpty();
        this.concealCovers = concealCovers;
    }

    // Scanner paths are already absolute. Resolve aliases only on untrusted inputs and old records.
    boolean contains(String path) {
        if (roots.isEmpty() || path == null || path.isEmpty()) return false;
        if (path.startsWith("/sdcard/") || path.startsWith("/storage/self/")
                || path.contains("/.") || path.contains("//")) path = Util.canonicalPath(path);
        for (String root : roots) {
            int end = root.length();
            if (path.regionMatches(true, 0, root, 0, end)
                    && (path.length() == end || path.charAt(end) == File.separatorChar)) return true;
        }
        return false;
    }

    static boolean hidden(String path) {
        PrivacyScope scope = current;
        return scope.locked && scope.contains(path);
    }

    static boolean hideCover(String path) {
        PrivacyScope scope = current;
        return (scope.locked || scope.concealCovers) && scope.contains(path);
    }

    /** Count started screens, so launching another reader doesn't start the background timer. */
    static final class Session {
        private int started;
        private long left = -1;
        boolean appVerified;

        void start() { started++; left = -1; }

        boolean stop(long now, boolean changing) {
            if (--started != 0 || changing) return false;
            left = now;
            return true;
        }

        boolean expire(long now, long delay) {
            if (left < 0 || now - left < delay) return false;
            left = -1;
            appVerified = false;
            return true;
        }
    }
}
