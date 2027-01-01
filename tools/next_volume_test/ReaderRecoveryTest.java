package com.rita.pdftool;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;

public final class ReaderRecoveryTest {
    private static void check(boolean result, String message) {
        if (!result) throw new AssertionError(message);
    }
    public static void main(String[] args) throws Exception {
        check(EpisodeRules.action(600000, 50, 90000, 60000, true, false, -1, -1) == 90000, "intro");
        check(EpisodeRules.action(600000, 500, 90000, 60000, false, false, -1, -1) == -1, "keep resume");
        check(EpisodeRules.action(600000, 540000, 90000, 60000, false, false, -1, -1) == 600000, "ending");
        check(EpisodeRules.action(600000, 540000, 90000, 60000, false, true, -1, -1) == -1, "manual credits");
        check(EpisodeRules.action(170000, 500, 90000, 60000, true, false, -1, -1) == -1, "short video");
        check(EpisodeRules.action(600000, 550000, 0, 60000, false, false, 1000, 550000) == 1000, "AB wins");
        check(EpisodeRules.seconds("3601") < 0 && EpisodeRules.seconds("  ") == 0, "duration bounds");
        for (int chapter=0; chapter<5000; chapter++) {
            int value = ReaderProgress.novelValue(chapter, .5f, 5000, false);
            check(ReaderProgress.novelChapter(value, 5000) == chapter, "all 5000 chapters reachable");
            check(ReaderProgress.novelFraction(value, 5000) == .5f, "restore in-chapter position");
        }
        check(ReaderProgress.novelValue(4999, 1, 5000, false) < ReaderProgress.NOVEL_TICKS, "no early finish");
        check(ReaderProgress.novelChapter(ReaderProgress.NOVEL_TICKS, 5000) == 4999, "last chapter");
        String history = "malformed";
        for (int i=0;i<9;i++) history = JumpPoint.prepend(history, new JumpPoint(i, .25f, false));
        history = JumpPoint.prepend(history, new JumpPoint(8, .25f, false));
        check(JumpPoint.list(history).size() == 5 && JumpPoint.list(history).get(4).index == 4, "5 unique jumps");
        history = JumpPoint.prepend(history, new JumpPoint(10, 1, true, 15, 237, 3));
        JumpPoint anchor = JumpPoint.list(history).get(0);
        check(anchor.done && anchor.raw == 15 && anchor.character == 237 && anchor.illustration == 3, "novel jump");
        check(ReaderProgress.value(0, 0f, 1, false) == 0, "single page");
        for (int total : new int[]{2, 3, 5, 100, 1001}) {
            check(ReaderProgress.value(total - 1, 0f, total, false) == 1000, "last page");
            for (int page = 0; page < total; ++page) {
                int value = ReaderProgress.value(page, 0f, total, false);
                check(ReaderProgress.page(value, total) == page, "slider round trip");
            }
        }
        check(ReaderProgress.value(1, .5f, 3, true) == 500, "vertical fractional page");
        check(ReaderProgress.sliderValue(3, .2f, 5, true, true) == 1000, "short final page ends above last page");
        check(ReaderProgress.sliderValue(0, .5f, 1, true, false) == 500, "single tall page");
        check(ReaderProgress.sliderValue(0, .1f, 1, true, true) == 1000, "single page end");
        check(ReaderProgress.sliderValue(3999, .99f, 4000, true, false) < 1000, "not finished by rounding");
        for (int count : new int[]{1, 2, 21, 12345}) {
            check(ReaderProgress.chapter(1000, count) == count - 1
                    && ReaderProgress.chapterFraction(1000, count) == 1f, "book end " + count);
            for (int tick = 0; tick < 1000; tick++) {
                int chapter = ReaderProgress.chapter(tick, count);
                float fraction = ReaderProgress.chapterFraction(tick, count);
                check(chapter < count && fraction < 1f
                        && ReaderProgress.sliderValue(chapter, fraction, count, true, false) == tick,
                        "novel slider round trip " + tick);
            }
        }
        check(VideoCompletion.seekToEnd(30000, 30000) && !VideoCompletion.seekToEnd(29999, 30000)
                && !VideoCompletion.seekToEnd(0, 0), "only explicit end completes video");
        check(LocalDocuments.comicMime("application/vnd.comicbook+zip"), "CBZ without extension");
        check(LocalDocuments.comicMime("application/zip; charset=UTF-8"), "ZIP parameters");
        check(!LocalDocuments.comicMime("application/epub+zip"), "EPUB belongs to novels");
        for (int operation = 0; operation < 3; ++operation) {
            int fail = operation;
            String message = BackupFormat.writeResult(() -> new java.io.OutputStream() {
                public void write(int value) throws java.io.IOException { if (fail == 0) throw new java.io.IOException(); }
                public void flush() throws java.io.IOException { if (fail == 1) throw new java.io.IOException(); }
                public void close() throws java.io.IOException { if (fail == 2) throw new java.io.IOException(); }
            }, "书架");
            check(message.startsWith("导出失败") && !message.contains("null"), "message-less error " + operation);
        }
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        check(BackupFormat.writeResult(() -> bytes, "书架").equals("备份已导出")
                && bytes.toString("UTF-8").equals("书架"), "successful backup");
        File cache = Files.createTempDirectory("reader-order").toFile();
        File root = new File(cache, "pdf-order");
        String dir = new File(cache, "书架").getAbsolutePath();
        ArrayList<String> paths = new ArrayList<>();
        for (int i = 0; i < 10000; i++) {
            paths.add(new File(dir, "关于目录恢复的第" + i + "卷（长路径、中文及空格） A+B.pdf").getAbsolutePath());
        }
        try {
            String key = ReadOrderStore.save(cache, dir, paths);
            check(key != null && key.length() == 36, "bounded activity state");
            check(paths.equals(ReadOrderStore.load(cache, dir, key)), "restore ten thousand entries in order");
            check(ReadOrderStore.load(cache, dir + "2", key) == null, "wrong directory");
            check(ReadOrderStore.load(cache, dir, "../" + key) == null, "invalid key");
            File entry = new File(root, key);
            Files.write(entry.toPath(), new byte[]{0, 10, 1});
            check(ReadOrderStore.load(cache, dir, key) == null, "damaged cache");
            Files.delete(entry.toPath());
            check(ReadOrderStore.load(cache, dir, key) == null, "evicted cache");
        } finally {
            File[] entries = root.listFiles();
            if (entries != null) for (File entry : entries) Files.deleteIfExists(entry.toPath());
            Files.deleteIfExists(root.toPath());
            Files.deleteIfExists(cache.toPath());
        }
        System.out.println("ReaderRecoveryTest OK (slider, comic MIME, 10000 paths)");
    }
}
