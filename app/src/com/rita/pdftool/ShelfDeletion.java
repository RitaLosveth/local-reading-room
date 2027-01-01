package com.rita.pdftool;

import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/** Explicit original-file actions. Removing a history entry never calls these methods. */
final class ShelfDeletion {
    static final String ACTION = "删除本地文件…";
    private ShelfDeletion() { }

    static void confirmBook(MainActivity host, int scope, String path) {
        List<String> one = Collections.singletonList(path);
        if (scope == Prefs.SCOPE_COMIC) ComicView.confirmOriginals(host, one, () -> {});
        else confirmBooks(host, scope, one, () -> {});
    }

    static void confirmBooks(MainActivity host, int scope, List<String> targets, Runnable afterConfirm) {
        if (targets.isEmpty() || (scope != Prefs.SCOPE_PDF && scope != Prefs.SCOPE_NOVEL)) return;
        String type = scope == Prefs.SCOPE_PDF ? " PDF " : "小说";
        AppDialogs.builder(host).setTitle("删除本地" + type + "文件？")
                .setMessage(describe(targets) + "\n\n只删除选中的原文件，不删除文件夹。此操作无法撤销。")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除本地文件", (d, w) -> host.withFileWriteAccess(() -> {
                    afterConfirm.run();
                    new Thread(() -> {
                        Set<String> removed = Util.deleteSelectedBooks(targets, scope);
                        host.runOnUiThread(() -> {
                            if (!removed.isEmpty()) {
                                forgetBooks(host, scope, removed);
                                if (scope == Prefs.SCOPE_PDF) HomeView.booksDeleted(host, removed);
                                else NovelView.booksDeleted(host, removed);
                                if (!host.isDestroyed()) host.booksDeleted(scope);
                            }
                            int failed = targets.size() - removed.size();
                            host.toast("已删除 " + removed.size() + " 个文件" + (failed == 0 ? ""
                                    : "，" + failed + " 个未删除，已保留记录，请检查文件位置和权限"));
                        });
                    }, "delete-books").start();
                })).show();
    }

    static String describe(List<String> paths) {
        if (paths.size() == 1) return paths.get(0);
        StringBuilder details = new StringBuilder("已选 " + paths.size() + " 项");
        for (int i = 0; i < Math.min(paths.size(), 4); i++) details.append('\n').append(paths.get(i));
        if (paths.size() > 4) details.append("\n…");
        return details.toString();
    }

    static void forgetBooks(MainActivity host, int scope, Set<String> removed) {
        Prefs.clearDeletedProgress(scope, removed);
        FileStatCache.invalidateAll(removed);
        HomeResumePins pins = new HomeResumePins(host);
        for (HomeResumePins.Pin pin : pins.entries())
            if (pin.kind == scope && removed.contains(pin.path)) pins.remove(pin, null);
    }

    static void confirmVideo(MainActivity host, Uri uri, boolean regranted) {
        if (uri == null) return;
        new Thread(() -> {
            VideoTarget target = VideoTarget.inspect(host, uri);
            host.runOnUiThread(() -> {
                if (host.isFinishing() || host.isDestroyed()) return;
                if (target == null) {
                    host.toast("无法核对原视频，请检查文件位置和访问权限");
                } else if (target.file == null && !target.writable) {
                    if (regranted) { host.toast("该文件仅可读取，未删除视频"); return; }
                    AppDialogs.builder(host).setTitle("需要视频写入权限")
                            .setMessage(target.label + "\n\n请在系统文件选择器中选择同一个视频，再确认删除。")
                            .setNegativeButton("取消", null)
                            .setPositiveButton("选择视频", (d,w) -> host.requestVideoDeleteAccess(uri)).show();
                } else {
                    AppDialogs.builder(host).setTitle("删除本地视频文件？")
                            .setMessage(target.label + "\n\n只删除此视频，不删除文件夹或其他视频。此操作无法撤销。")
                            .setNegativeButton("取消", null)
                            .setPositiveButton("删除本地文件", (d,w) -> {
                                if (target.file == null) deleteVideo(host, target);
                                else host.withFileWriteAccess(() -> deleteVideo(host, target));
                            }).show();
                }
            });
        }, "check-video-original").start();
    }

    private static void deleteVideo(MainActivity host, VideoTarget confirmed) {
        new Thread(() -> {
            boolean removed = confirmed.delete(host);
            host.runOnUiThread(() -> {
                if (removed) {
                    new VideoHistory(host).forgetDeleted(confirmed.uri);
                    if (!host.isDestroyed()) host.libraryFilesChanged(1 << LibraryInventory.VIDEO);
                    host.toast("已删除本地视频");
                } else host.toast("视频未删除，已保留记录，请检查文件是否变动或只读");
            });
        }, "delete-video").start();
    }

    private static final class VideoTarget {
        final Uri uri;
        final File file;
        final String label;
        final long size, modified;
        final boolean writable;

        VideoTarget(Uri uri, File file, String label, long size, long modified, boolean writable) {
            this.uri = uri;
            this.file = file;
            this.label = label;
            this.size = size;
            this.modified = modified;
            this.writable = writable;
        }

        static VideoTarget inspect(MainActivity host, Uri uri) {
            try {
                // A library item may be stored as either a file URI or a local document URI.
                String path = VideoHistory.isLocalFile(uri) ? uri.getPath() :
                        Util.hasAllFiles(host) && "com.android.externalstorage.documents".equals(uri.getAuthority())
                                ? LocalDocuments.path(uri, false) : null;
                if (path != null) {
                    File f = new File(path);
                    if (Util.originalFile(f) && VideoFormats.accepts(f.getName(), null))
                        return new VideoTarget(uri, f, path, f.length(), f.lastModified(), true);
                }
                if (!VideoHistory.isDocument(uri) || !DocumentsContract.isDocumentUri(host, uri)) return null;
                String[] columns = {Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
                        Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS};
                try (Cursor c = host.getContentResolver().query(uri, columns, null, null, null)) {
                    if (c == null || !c.moveToFirst() || c.getCount() != 1) return null;
                    String name = c.getString(0), mime = c.getString(1);
                    if (name == null || mime == null || Document.MIME_TYPE_DIR.equals(mime)
                            || !VideoFormats.accepts(name, mime)) return null;
                    boolean writable = (c.getInt(4) & Document.FLAG_SUPPORTS_DELETE) != 0
                            && host.checkCallingOrSelfUriPermission(uri, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                            == PackageManager.PERMISSION_GRANTED;
                    return new VideoTarget(uri, null, name, c.getLong(2), c.getLong(3), writable);
                }
            } catch (RuntimeException unavailable) { return null; }
        }

        boolean delete(MainActivity host) {
            VideoTarget now = inspect(host, uri);
            if (now == null || !now.writable || !label.equals(now.label) || size != now.size
                    || modified != now.modified || !java.util.Objects.equals(file, now.file)) return false;
            try {
                // https://developer.android.com/training/data-storage/shared/documents-files#delete
                return file != null ? file.delete() : DocumentsContract.deleteDocument(host.getContentResolver(), uri);
            } catch (IOException | RuntimeException denied) { return false; }
        }
    }
}
