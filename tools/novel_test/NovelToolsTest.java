package com.rita.pdftool;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.CancellationException;

public final class NovelToolsTest {
    private static int checks;
    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        checks++;
    }
    private static TxtNovelSource book(File file, String text) throws Exception {
        Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
        return new TxtNovelSource(file);
    }
    private static TxtNovelSource refresh(File file, TxtNovelSource prior, String text) throws Exception {
        Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
        return new TxtNovelSource(file, TxtNovelSource.Encoding.AUTO, NovelChapterRules.defaultCompiled(),
                prior.byteCount, prior.fingerprint);
    }
    public static void main(String[] args) throws Exception {
        File file = File.createTempFile("novel-extra", ".txt");
        try {
            String astral = new String(Character.toChars(0x20001));
            String shortText = "第一章 开始\n甲 乙！A1" + astral + "。🍀\n第二章 重逢\n甲乙，甲乙";
            TxtNovelSource src = book(file, shortText);
            NovelAnalysis stats = new NovelAnalysis(src);
            check(stats.total() == 9 && stats.chapter(0) == 5, "count letters, digits and astral");
            check(stats.position(1, src.text(1), 3) == 7, "prefix and punctuation");
            check(stats.position(0, src.text(0), 0) == 0, "first position");
            List<NovelAnalysis.Match> hits = NovelAnalysis.find(src, "甲乙");
            check(hits.size() == 1 && hits.get(0).count == 2 && hits.get(0).offsets.get(1) == 3, "group offsets");
            check(NovelAnalysis.find(src, "a1").size() == 1 && NovelAnalysis.find(src, ".").isEmpty(), "literal");
            check(NovelAnalysis.find(src, " ").isEmpty(), "empty query");
            StringBuilder big = new StringBuilder("第一章 长文\n");
            for (int i = 0; i < 511; i++) big.append('字');
            big.append(astral).append("尾");
            src = book(file, big.toString());
            stats = new NovelAnalysis(src);
            check(stats.total() == 513 && stats.position(0, src.text(0), 513) == 512, "surrogate at block");
            check(stats.position(0, src.text(0), 512) == 511, "half surrogate excluded");
            hits = NovelAnalysis.find(src, "字");
            check(hits.get(0).count == 511 && hits.get(0).offsets.size() == 100, "context limit only");
            String line = "江边的长满青苔的古老石阶没入水中。";
            String a = "第二章 河边\n" + line + "\n" + line + "\n请收藏本站 www.example.com\n";
            String b = "第三章 河边\n" + line + "\n" + line + "\n请收藏本站 www.example.com\n";
            String c = "第四章 回忆\n请收藏本站的字样写在纸上。\n真正的正文。";
            TxtNovelSource raw = book(file, a + b + c);
            NovelCleanup cleaned = new NovelCleanup(raw, 7);
            check(cleaned.chapters == 1 && cleaned.paragraphs == 1 && cleaned.ads == 1, "find duplicates and ad");
            check(cleaned.result.chapterCount() == 2 && cleaned.result.text(0).equals(line), "cleaned text");
            check(cleaned.result.text(1).contains("请收藏"), "keep inline");
            check(cleaned.result.sourceRow(1) == 2 && cleaned.result.chapterForRow(2) == 1, "source row");
            check(cleaned.result.original().text(0).contains("本站") && raw.chapterCount() == 3, "reversible");
            check(new NovelCleanup(raw, 0).result.text(0).equals(raw.text(0)), "off");
            check(new NovelCleanup(raw, 4).result.chapterCount() == 3, "independent toggles");
            check(new NovelCleanup(raw, 2).result.text(0).contains("本站"), "only repetitions");
            TxtNovelSource longer = refresh(file, raw, a + b + c + "\n第一章 早春\n春天。");
            check(longer.appended && longer.chapterCount() == 4, "append");
            int relocated = longer.chapterForRow(raw.sourceRow(0));
            check(relocated != 0 && longer.title(relocated).equals(raw.title(0)), "append before in sorted order");
            check(!refresh(file, raw, "改动" + a + b + c).appended, "not replaced");
            check(!refresh(file, raw, a).appended, "not truncated");
            check(!refresh(file, raw, a+b+c).appended, "unchanged");
            check(refresh(file, raw, a+b+c+"后续").appended, "continuation");
            NovelAnalysis.Pace pace = new NovelAnalysis.Pace();
            pace.observe(0, 0);
            check(!pace.observe(10000, 5000) && pace.speed()==0, "skip seek");
            pace.reset(); pace.observe(0, 0);
            pace.observe(100, 20000);
            check(pace.speed()==0, "too early");
            pace.observe(150, 30000);
            check(pace.speed()==300 && pace.remaining(600).equals("约 2 分钟"), "own pace");
            check(!pace.observe(0, 40000) && !pace.observe(1000, 300000), "backward and idle");
            check(NovelAnalysis.speechEnd("你好！再见。", 0)==3, "sentence boundary");
            String chunk = big.substring(8, 187) + astral + "后";
            check(NovelAnalysis.speechEnd(chunk, 0)==179, "speech surrogate");
            StringBuilder longBook = new StringBuilder();
            for (int i=1; i<=5000; i++) longBook.append("第").append(i).append("章 长路\n叶子落下。\n");
            src=book(file, longBook.toString());
            stats=new NovelAnalysis(src);
            check(stats.total()==20000 && stats.chapter(4999)==4, "5000 chapters");
            Thread.currentThread().interrupt();
            try { new NovelAnalysis(src); throw new AssertionError("cancelled"); }
            catch (CancellationException expected) { check(Thread.interrupted(), "cancel index"); }
            System.out.println("NovelToolsTest passed " + checks);
        } finally { Files.deleteIfExists(file.toPath()); }
    }
}
