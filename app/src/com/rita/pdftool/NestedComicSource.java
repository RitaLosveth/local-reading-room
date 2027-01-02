package com.rita.pdftool;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.List;

/** 按外包自然序将每个内包原位替换为其图片。只展开一层，保留外包作为阅读记录的身份。 */
final class NestedComicSource extends ComicSource {
    private static final int MAX_VOLUMES = 64;
    private static final int MAX_PAGES = 100000;
    private static final long MAX_BYTES = 2L * 1024 * 1024 * 1024;
    private static final long RESERVE = 64L * 1024 * 1024;
    private static final String PREFIX = "comic_volume_";
    private static boolean swept;

    private static final class Page {
        final ComicSource source;
        final int index;
        final String prefix;

        Page(ComicSource source, int index, String prefix) {
            this.source = source;
            this.index = index;
            this.prefix = prefix;
        }
    }

    private final ComicSource outer;
    private final List<Page> pages = new ArrayList<>();
    private final List<ComicSource> volumes = new ArrayList<>();
    private final List<File> files = new ArrayList<>();
    private long remaining = MAX_BYTES;
    private int skipped;
    private String reason;

    private NestedComicSource(ComicSource outer) {
        this.outer = outer;
    }

    static ComicSource expand(ComicSource outer, File cache, int limit) throws IOException {
        for (int i = 0; i < outer.count(); i++) {
            if (!isComicName(outer.name(i))) continue;
            NestedComicSource book = new NestedComicSource(outer);
            boolean ready = false;
            try {
                book.collect(cache, limit);
                ready = true;
                return book;
            } finally {
                if (!ready) book.close();
            }
        }
        return outer;
    }

    private void collect(File cache, int limit) throws IOException {
        int attempts = 0;
        for (int i = 0; i < outer.count() && pages.size() < limit; i++) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已停止读取");
            if (isImageName(outer.name(i))) {
                add(outer, i, "");
                continue;
            }
            if (++attempts > MAX_VOLUMES) throw new IOException("内层压缩包超过 64 个，请分开阅读");
            try {
                appendVolume(i, cache, limit);
            } catch (InterruptedIOException cancelled) {
                throw cancelled;
            } catch (IOException bad) {
                skipped++;
                if (reason == null) reason = bad.getMessage();
            }
        }
        if (pages.isEmpty()) throw new IOException("内层压缩包无法读取：" + reason);
    }

    private void add(ComicSource src, int index, String prefix) throws IOException {
        if (pages.size() >= MAX_PAGES) throw new IOException("漫画页数超过 10 万页，请分开阅读");
        pages.add(new Page(src, index, prefix));
    }

    private void appendVolume(int i, File cache, int limit) throws IOException {
        long size = outer.length(i);
        if (size <= 0 || size > remaining) throw new IOException("内包大小无效或累计超过 2 GB");
        if (cache == null) throw new IOException("无法访问漫画缓存");
        sweepOnce(cache);
        if (cache.getUsableSpace() < size + RESERVE)
            throw new IOException("缓存空间不足，请清理后重试");
        remaining -= size;
        File tmp = File.createTempFile(PREFIX, ".tmp", cache);
        ComicSource inner = null;
        boolean keep = false;
        int start = pages.size();
        try {
            outer.copyVolume(i, tmp, size);
            if (tmp.length() != size) throw new IOException("内包不完整");
            // 使用原始容器入口，不再递归；路径仅用于显示或区分不同卷的同名图片。
            inner = ComicSource.openArchive(tmp, cache);
            String prefix = outer.name(i) + "/";
            for (int j = 0; j < inner.count() && pages.size() < limit; j++) {
                if (isImageName(inner.name(j))) add(inner, j, prefix);
            }
            if (pages.size() == start) throw new IOException("仅支持一层内包，请先解压最外层");
            volumes.add(inner);
            files.add(tmp);
            keep = true;
        } finally {
            if (!keep) {
                pages.subList(start, pages.size()).clear();
                try {
                    if (inner != null) inner.close();
                } finally {
                    tmp.delete();
                }
            }
        }
    }

    // 应用为单进程。只在首次创建前回收上次进程意外退出的缓存，避免误删并行封面任务的文件。
    private static synchronized void sweepOnce(File cache) {
        if (swept) return;
        File[] old = cache.listFiles((dir, name) -> name.startsWith(PREFIX) && name.endsWith(".tmp"));
        if (old != null) for (File f : old) if (f.isFile()) f.delete();
        swept = true;
    }

    @Override int count() { return pages.size(); }
    @Override String name(int i) {
        Page p = pages.get(i);
        return p.prefix + p.source.name(p.index);
    }
    @Override long length(int i) {
        Page p = pages.get(i);
        return p.source.length(p.index);
    }
    @Override InputStream open(int i) throws IOException {
        Page p = pages.get(i);
        return p.source.open(p.index);
    }
    @Override String kind() { return outer.kind() + "（合集）"; }
    @Override String warning() {
        return skipped == 0 ? null : "已跳过 " + skipped + " 个内层压缩包：" + reason;
    }

    @Override public void close() throws IOException {
        for (ComicSource volume : volumes) {
            try { volume.close(); } catch (IOException ignored) { }
        }
        for (File file : files) file.delete();
        volumes.clear();
        files.clear();
        outer.close();
    }
}
