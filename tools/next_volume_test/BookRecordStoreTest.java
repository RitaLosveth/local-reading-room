package com.rita.pdftool;

import android.content.SharedPreferences;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 原生按书存储层（{@link BookRecordStore}）迁移协议与删重合并记录（{@link Prefs#mergeBookRecords}）单测。
 */
public final class BookRecordStoreTest {

    private static int pass = 0, fail = 0;

    private static void check(String name, boolean ok) {
        if (ok) {
            pass++;
            System.out.println("  ✓ " + name);
        } else {
            fail++;
            System.out.println("  ✗ " + name);
        }
    }

    private static SharedPreferences memoryPrefs() {
        Map<String, Object> data = new HashMap<>();
        return (SharedPreferences) Proxy.newProxyInstance(BookRecordStoreTest.class.getClassLoader(),
                new Class[]{SharedPreferences.class}, (p, m, a) -> {
                    String n = m.getName();
                    if ("edit".equals(n)) {
                        Map<String, Object> changes = new HashMap<>();
                        return Proxy.newProxyInstance(BookRecordStoreTest.class.getClassLoader(),
                                new Class[]{SharedPreferences.Editor.class}, (ed, em, ea) -> {
                                    String op = em.getName();
                                    if (op.startsWith("put")) changes.put((String) ea[0], ea[1]);
                                    else if ("remove".equals(op)) changes.put((String) ea[0], null);
                                    else if ("apply".equals(op) || "commit".equals(op)) {
                                        changes.forEach((k, v) -> {
                                            if (v == null) data.remove(k);
                                            else data.put(k, v);
                                        });
                                        changes.clear();
                                        return "commit".equals(op) ? Boolean.TRUE : null;
                                    }
                                    return ed;
                                });
                    }
                    if ("getAll".equals(n)) return new HashMap<>(data);
                    if ("contains".equals(n)) return data.containsKey(a[0]);
                    if (n.startsWith("get")) return data.containsKey(a[0]) ? data.get(a[0]) : a[1];
                    return null;
                });
    }

    private static void resetPrefs() throws Exception {
        Field spField = Prefs.class.getDeclaredField("sp");
        spField.setAccessible(true);
        spField.set(null, memoryPrefs());
    }

    public static void main(String[] args) throws Exception {
        System.out.println("=== 旧 SharedPreferences 按书键迁移解析 ===");
        String path = "/storage/emulated/0/Books/test.txt";
        String hash = Prefs.keyOf(path);
        Map<String, Object> legacy = new HashMap<>();
        legacy.put("pgpath_" + hash, path);
        legacy.put("pg2_" + hash, "5,20,0.45");
        legacy.put("nch_" + hash, 3);
        legacy.put("nbk_" + hash, "12,350,0.6,false,-1");
        legacy.put("rt_" + hash, 1800L);
        legacy.put("ot_" + hash, 999999L);
        legacy.put("read_" + hash, true);
        legacy.put("vert_" + hash, false);
        legacy.put("comicrtl_" + hash, true);
        legacy.put("br_" + hash, 0.75f);
        legacy.put("txt_enc_" + hash, "GB");
        legacy.put("novel_style_book_" + hash, "{\"size\":20}");
        legacy.put("dark", true); // 全局设置不得被当作按书键清理

        Map<String, BookRecordStore.Record> parsed = BookRecordStore.extractLegacyRecords(legacy);
        BookRecordStore.Record rec = parsed.get(hash);
        check("解析出目标按书记录", rec != null && path.equals(rec.path));
        check("还原页码/总页数/比例", rec.page == 5 && rec.total == 20 && Math.abs(rec.ratio - 0.45f) < 0.001f);
        check("还原小说章号与位置", rec.novelChapter == 3 && "12,350,0.6,false,-1".equals(rec.novelBook));
        check("还原时长/打开时间/已读", rec.readSeconds == 1800L && rec.openTime == 999999L && rec.read);
        check("还原单书方向/亮度/编码/排版",
                Boolean.FALSE.equals(rec.vertical) && Boolean.TRUE.equals(rec.comicRtl)
                        && rec.brightness != null && Math.abs(rec.brightness - 0.75f) < 0.001f
                        && "GB".equals(rec.txtEncoding) && "{\"size\":20}".equals(rec.novelStyle));
        List<String> toRemove = BookRecordStore.collectLegacyPrefKeys(legacy);
        check("迁移清理列表包含全部按书键且不误删全局 dark 键",
                toRemove.size() == 12 && !toRemove.contains("dark"));

        System.out.println("=== 内存存储空记录自动裁剪 ===");
        BookRecordStore store = BookRecordStore.openMemory();
        store.mutate("abc", r -> { r.page = 2; r.total = 10; });
        check("写入后可 O(1) 读取", store.get("abc") != null && store.get("abc").page == 2);
        store.mutate("abc", r -> { r.page = -1; r.total = 0; });
        check("清空全部字段后自动移除空行", store.get("abc") == null && store.size() == 0);

        System.out.println("=== 智能书库删重合并进度与收藏 ===");
        resetPrefs();
        java.nio.file.Path tmpDir = java.nio.file.Files.createTempDirectory("dup-merge");
        java.nio.file.Path dupFile = java.nio.file.Files.createFile(tmpDir.resolve("dup.pdf"));
        java.nio.file.Path keepFile = java.nio.file.Files.createFile(tmpDir.resolve("keep.pdf"));
        try {
            String dup = Util.canonicalPath(dupFile.toAbsolutePath().toString());
            String keep = Util.canonicalPath(keepFile.toAbsolutePath().toString());
            Prefs.setProgress(dup, 42, 100, 0.3f);
            Prefs.addReadSeconds(dup, 600);
            Prefs.setOpenTime(dup, 5000L);
            Prefs.markRead(dup);
            Prefs.setVerticalFor(dup, false);
            Prefs.setBrightnessFor(dup, 0.6f);
            Prefs.toggleFav(Prefs.FAV_SCOPE_PDF, dup);
            Prefs.setRecentRaw(Prefs.joinPathList(Arrays.asList(dup, keep)));
            Prefs.setResumePin(Prefs.SCOPE_PDF, dup);

            // 保留文件原有进度较浅，时长也较小
            Prefs.setProgress(keep, 10, 100, 0.1f);
            Prefs.addReadSeconds(keep, 120);
            Prefs.setOpenTime(keep, 2000L);

            boolean merged = Prefs.mergeBookRecords(dup, keep);
            check("mergeBookRecords 返回成功", merged);
            Prefs.Progress kp = Prefs.getProgress(keep);
            check("保留文件继承更靠前的进度", kp != null && kp.page == 42 && Math.abs(kp.ratio - 0.3f) < 0.001f);
            check("保留文件继承更大的时长与打开时间", Prefs.getReadSeconds(keep) == 600 && Prefs.getOpenTime(keep) == 5000L);
            check("保留文件继承收藏、首页固定与单书设置",
                    Prefs.isFav(Prefs.FAV_SCOPE_PDF, keep) && !Prefs.isFav(Prefs.FAV_SCOPE_PDF, dup)
                            && keep.equals(Prefs.resumePin(Prefs.SCOPE_PDF))
                            && Boolean.FALSE.equals(Prefs.getVerticalFor(keep))
                            && Prefs.getBrightnessFor(keep) != null && Math.abs(Prefs.getBrightnessFor(keep) - 0.6f) < 0.001f);
            check("待删副本残留进度已清理且最近列表去重为保留路径",
                    Prefs.getProgress(dup) == null
                            && Collections.singletonList(keep).equals(Prefs.splitPathList(Prefs.getRecentRaw())));
        } finally {
            java.nio.file.Files.deleteIfExists(dupFile);
            java.nio.file.Files.deleteIfExists(keepFile);
            java.nio.file.Files.deleteIfExists(tmpDir);
        }

        System.out.println();
        System.out.println("通过 " + pass + " / " + (pass + fail));
        if (fail > 0) System.exit(1);
    }
}
