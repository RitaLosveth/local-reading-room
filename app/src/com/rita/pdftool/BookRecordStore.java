package com.rita.pdftool;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 按书阅读记录的原生 SQLite 存储层（零外部依赖，兼容 Android 7.0+ 与 PC 内存单测）。
 *
 * <p>设计目标：
 * <ul>
 *   <li>将高频变更、数量可达数万条的按书数据（进度、路径、时长、打开时间、单书排版/亮度/方向等）
 *       从 {@code SharedPreferences} 迁至独立 WAL 模式 SQLite 数据库 {@code book_records.db}，
 *       彻底消除大书库冷启动 XML 全量解析与翻页整文件重写；</li>
 *   <li>启动时单次加载进内存 {@link ConcurrentHashMap}，主线程所有查询保持 O(1) 零 I/O；</li>
 *   <li>写入时立即更新内存镜像，并通过单线程串行执行器按行或事务异步落盘；</li>
 *   <li>当 PC 单测通过反射注入内存 {@code SharedPreferences} 时，自动退化为内存存储并兼容
 *       测试直接写入 {@code sp} 的旧键。</li>
 * </ul>
 */
final class BookRecordStore {

    private static final String DB_NAME = "book_records.db";
    private static final int DB_VERSION = 1;
    private static final String TABLE = "book_records";

    static final String KEY_MIGRATED = "book_db_migrated";

    static final class Record {
        final String hash;
        String path;
        int page = -1;
        int total;
        float ratio;
        int novelChapter = -1;
        String novelBook;
        long readSeconds;
        long openTime;
        boolean read;
        Boolean vertical;
        Boolean comicRtl;
        Float brightness;
        String txtEncoding;
        String novelStyle;

        Record(String hash) {
            this.hash = hash;
        }

        Record copy() {
            Record r = new Record(hash);
            r.path = path;
            r.page = page;
            r.total = total;
            r.ratio = ratio;
            r.novelChapter = novelChapter;
            r.novelBook = novelBook;
            r.readSeconds = readSeconds;
            r.openTime = openTime;
            r.read = read;
            r.vertical = vertical;
            r.comicRtl = comicRtl;
            r.brightness = brightness;
            r.txtEncoding = txtEncoding;
            r.novelStyle = novelStyle;
            return r;
        }

        boolean hasProgress() { return page >= 0; }
        boolean hasNovel() { return novelChapter >= 0 || novelBook != null; }

        boolean hasHistory() {
            return hasProgress() || hasNovel() || read || readSeconds > 0 || openTime > 0;
        }

        boolean isEmpty() {
            return path == null
                    && page < 0
                    && novelChapter < 0
                    && novelBook == null
                    && readSeconds <= 0
                    && openTime <= 0
                    && !read
                    && vertical == null
                    && comicRtl == null
                    && brightness == null
                    && txtEncoding == null
                    && novelStyle == null;
        }

        void clearReadingHistory() {
            path = null;
            page = -1;
            total = 0;
            ratio = 0f;
            novelChapter = -1;
            novelBook = null;
            readSeconds = 0;
            openTime = 0;
            read = false;
            vertical = null;
            comicRtl = null;
            brightness = null;
        }

        void clearOrphanFields() {
            path = null;
            page = -1;
            total = 0;
            ratio = 0f;
            novelChapter = -1;
            novelBook = null;
            readSeconds = 0;
            openTime = 0;
            read = false;
            vertical = null;
            comicRtl = null;
            brightness = null;
        }
    }

    interface Mutator {
        void apply(Record record);
    }

    interface BatchEditor {
        Record edit(String hash);
        Record peek(String hash);
        void delete(String hash);
    }

    interface BatchTask {
        void run(BatchEditor editor);
    }

    private final ConcurrentHashMap<String, Record> cache = new ConcurrentHashMap<>();
    private final Object writeLock = new Object();
    private final DbHelper dbHelper;
    private final ExecutorService io;

    /** 生产模式：使用原生 SQLite 持久化。 */
    static BookRecordStore openSqlite(Context context) {
        BookRecordStore store = new BookRecordStore(new DbHelper(context.getApplicationContext()));
        store.loadAllFromDb();
        return store;
    }

    /** 内存模式：用于 PC 无 Android SQLite 环境的单元测试。 */
    static BookRecordStore openMemory() {
        return new BookRecordStore(null);
    }

    private BookRecordStore(DbHelper helper) {
        this.dbHelper = helper;
        this.io = helper == null ? null : Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "book-record-db");
            t.setDaemon(true);
            return t;
        });
    }

    Record get(String hash) {
        if (hash == null || hash.isEmpty()) return null;
        Record r = cache.get(hash);
        return r == null ? null : r.copy();
    }

    List<Record> allRecords() {
        List<Record> out = new ArrayList<>(cache.size());
        for (Record r : cache.values()) {
            out.add(r.copy());
        }
        return out;
    }

    int size() { return cache.size(); }

    void mutate(String hash, Mutator mutator) {
        if (hash == null || hash.isEmpty() || mutator == null) return;
        Record snapshot;
        boolean remove;
        synchronized (writeLock) {
            Record existing = cache.get(hash);
            Record next = existing == null ? new Record(hash) : existing.copy();
            mutator.apply(next);
            remove = next.isEmpty();
            if (remove) {
                cache.remove(hash);
                snapshot = null;
            } else {
                cache.put(hash, next);
                snapshot = next.copy();
            }
        }
        persistSingleAsync(hash, snapshot, remove);
    }

    void mutateBatch(BatchTask task) {
        if (task == null) return;
        final Map<String, Record> dirty = new LinkedHashMap<>();
        synchronized (writeLock) {
            BatchEditor editor = new BatchEditor() {
                @Override public Record edit(String hash) {
                    if (dirty.containsKey(hash)) {
                        Record r = dirty.get(hash);
                        if (r != null) return r;
                    }
                    Record existing = cache.get(hash);
                    Record copy = existing == null ? new Record(hash) : existing.copy();
                    dirty.put(hash, copy);
                    return copy;
                }

                @Override public Record peek(String hash) {
                    if (dirty.containsKey(hash)) return dirty.get(hash);
                    return cache.get(hash);
                }

                @Override public void delete(String hash) {
                    dirty.put(hash, null);
                }
            };
            task.run(editor);
            for (Map.Entry<String, Record> entry : dirty.entrySet()) {
                String h = entry.getKey();
                Record r = entry.getValue();
                if (r == null || r.isEmpty()) {
                    cache.remove(h);
                    entry.setValue(null);
                } else {
                    cache.put(h, r);
                    entry.setValue(r.copy());
                }
            }
        }
        if (!dirty.isEmpty()) {
            persistBatchAsync(dirty);
        }
    }

    /** 同步从旧 SharedPreferences 一次性迁移按书数据到 SQLite，成功后精简 XML。 */
    void migrateFromPrefsIfNeeded(SharedPreferences sp) {
        if (sp == null || sp.getBoolean(KEY_MIGRATED, false)) return;
        Map<String, ?> all = sp.getAll();
        Map<String, Record> parsed = extractLegacyRecords(all);
        List<String> keysToRemove = collectLegacyPrefKeys(all);
        if (!parsed.isEmpty()) {
            Map<String, Record> toPersist = new LinkedHashMap<>();
            synchronized (writeLock) {
                for (Map.Entry<String, Record> entry : parsed.entrySet()) {
                    String hash = entry.getKey();
                    Record incoming = entry.getValue();
                    Record cur = cache.get(hash);
                    Record merged = cur == null ? incoming : mergeLegacyIntoExisting(cur.copy(), incoming);
                    if (!merged.isEmpty()) {
                        cache.put(hash, merged);
                        toPersist.put(hash, merged.copy());
                    }
                }
            }
            // 迁移必须同步落盘 SQLite 成功后再清理 SharedPreferences，避免中途崩溃丢数据。
            if (!persistBatchSync(toPersist)) return;
        }
        SharedPreferences.Editor ed = sp.edit();
        for (String k : keysToRemove) ed.remove(k);
        ed.putBoolean(KEY_MIGRATED, true).apply();
    }

    /**
     * 供内存测试模式把测试代码直接塞进 SharedPreferences 的旧键同步导入内存表，
     * 兼容如 {@code BackupRoundTripTest.restoreOldPaths} 一类的测试夹具。
     */
    void absorbFromSharedPrefs(SharedPreferences sp) {
        if (sp == null) return;
        Map<String, ?> all = sp.getAll();
        Map<String, Record> parsed = extractLegacyRecords(all);
        if (parsed.isEmpty()) return;
        synchronized (writeLock) {
            for (Map.Entry<String, Record> entry : parsed.entrySet()) {
                String hash = entry.getKey();
                Record cur = cache.get(hash);
                Record merged = cur == null ? entry.getValue() : mergeLegacyIntoExisting(cur.copy(), entry.getValue());
                if (!merged.isEmpty()) cache.put(hash, merged);
            }
        }
    }

    /** 解析 SharedPreferences 全量快照中的全部按书键，纯 Java 可在 PC 单测验证。 */
    static Map<String, Record> extractLegacyRecords(Map<String, ?> data) {
        Map<String, Record> map = new LinkedHashMap<>();
        if (data == null || data.isEmpty()) return map;
        // 先收集 pgidx 里的历史路径，便于把路径挂回对应 hash
        Object idxObj = data.get("pgidx");
        if (idxObj instanceof String) {
            for (String path : Prefs.splitPathList((String) idxObj)) {
                if (path == null || path.isEmpty()) continue;
                String hash = Prefs.keyOf(path);
                Record r = map.computeIfAbsent(hash, Record::new);
                if (r.path == null) r.path = path;
            }
        }
        for (Map.Entry<String, ?> entry : data.entrySet()) {
            String k = entry.getKey();
            Object v = entry.getValue();
            if (k == null || v == null) continue;
            if (k.startsWith("pgpath_") && v instanceof String) {
                String hash = k.substring("pgpath_".length());
                if (!hash.isEmpty()) map.computeIfAbsent(hash, Record::new).path = (String) v;
            } else if (k.startsWith("pg2_") && v instanceof String) {
                String hash = k.substring("pg2_".length());
                if (hash.isEmpty()) continue;
                int[] parsed = parsePg2((String) v);
                if (parsed != null) {
                    Record r = map.computeIfAbsent(hash, Record::new);
                    r.page = parsed[0];
                    r.total = parsed[1];
                    r.ratio = Float.intBitsToFloat(parsed[2]);
                }
            } else if (k.startsWith("nch_") && v instanceof Number) {
                String hash = k.substring("nch_".length());
                if (!hash.isEmpty()) {
                    map.computeIfAbsent(hash, Record::new).novelChapter = Math.max(0, ((Number) v).intValue());
                }
            } else if (k.startsWith("nbk_") && v instanceof String) {
                String hash = k.substring("nbk_".length());
                if (!hash.isEmpty()) map.computeIfAbsent(hash, Record::new).novelBook = (String) v;
            } else if (k.startsWith("rt_") && v instanceof Number) {
                String hash = k.substring("rt_".length());
                if (!hash.isEmpty()) map.computeIfAbsent(hash, Record::new).readSeconds = Math.max(0L, ((Number) v).longValue());
            } else if (k.startsWith("ot_") && v instanceof Number) {
                String hash = k.substring("ot_".length());
                if (!hash.isEmpty()) map.computeIfAbsent(hash, Record::new).openTime = Math.max(0L, ((Number) v).longValue());
            } else if (k.startsWith("read_") && v instanceof Boolean) {
                String hash = k.substring("read_".length());
                if (!hash.isEmpty() && (Boolean) v) map.computeIfAbsent(hash, Record::new).read = true;
            } else if (k.startsWith("vert_") && v instanceof Boolean) {
                String hash = k.substring("vert_".length());
                if (!hash.isEmpty()) map.computeIfAbsent(hash, Record::new).vertical = (Boolean) v;
            } else if (k.startsWith("comicrtl_") && v instanceof Boolean) {
                String hash = k.substring("comicrtl_".length());
                if (!hash.isEmpty()) map.computeIfAbsent(hash, Record::new).comicRtl = (Boolean) v;
            } else if (k.startsWith("br_") && v instanceof Number) {
                String hash = k.substring("br_".length());
                if (!hash.isEmpty()) {
                    float f = ((Number) v).floatValue();
                    map.computeIfAbsent(hash, Record::new).brightness = Math.max(0.2f, Math.min(1f, f));
                }
            } else if (k.startsWith("txt_enc_") && v instanceof String) {
                String hash = k.substring("txt_enc_".length());
                if (!hash.isEmpty()) map.computeIfAbsent(hash, Record::new).txtEncoding = (String) v;
            } else if (k.startsWith("novel_style_book_") && v instanceof String) {
                String hash = k.substring("novel_style_book_".length());
                if (!hash.isEmpty()) map.computeIfAbsent(hash, Record::new).novelStyle = (String) v;
            }
        }
        // 只保留有实际内容的记录（若某 hash 只来自 pgidx 但无任何进度/历史/单书设置，保留 path 以便兼容）
        return map;
    }

    static List<String> collectLegacyPrefKeys(Map<String, ?> data) {
        List<String> keys = new ArrayList<>();
        if (data == null) return keys;
        for (String k : data.keySet()) {
            if (isMigratedBookKey(k)) keys.add(k);
        }
        return keys;
    }

    static boolean isMigratedBookKey(String k) {
        if (k == null) return false;
        return "pgidx".equals(k)
                || k.startsWith("pgpath_")
                || k.startsWith("pg2_")
                || k.startsWith("nch_")
                || k.startsWith("nbk_")
                || k.startsWith("rt_")
                || k.startsWith("ot_")
                || k.startsWith("read_")
                || k.startsWith("vert_")
                || k.startsWith("comicrtl_")
                || k.startsWith("br_")
                || k.startsWith("txt_enc_")
                || k.startsWith("novel_style_book_");
    }

    private static Record mergeLegacyIntoExisting(Record existing, Record legacy) {
        if (existing.path == null && legacy.path != null) existing.path = legacy.path;
        if (existing.page < 0 && legacy.page >= 0) {
            existing.page = legacy.page;
            existing.total = legacy.total;
            existing.ratio = legacy.ratio;
        }
        if (existing.novelChapter < 0 && legacy.novelChapter >= 0) existing.novelChapter = legacy.novelChapter;
        if (existing.novelBook == null && legacy.novelBook != null) existing.novelBook = legacy.novelBook;
        existing.readSeconds = Math.max(existing.readSeconds, legacy.readSeconds);
        existing.openTime = Math.max(existing.openTime, legacy.openTime);
        existing.read = existing.read || legacy.read;
        if (existing.vertical == null) existing.vertical = legacy.vertical;
        if (existing.comicRtl == null) existing.comicRtl = legacy.comicRtl;
        if (existing.brightness == null) existing.brightness = legacy.brightness;
        if (existing.txtEncoding == null) existing.txtEncoding = legacy.txtEncoding;
        if (existing.novelStyle == null) existing.novelStyle = legacy.novelStyle;
        return existing;
    }

    private static int[] parsePg2(String raw) {
        try {
            String[] parts = raw.split(",");
            int pg = Math.max(0, Integer.parseInt(parts[0].trim()));
            int total = parts.length > 1 ? Math.max(0, Integer.parseInt(parts[1].trim())) : 0;
            float ratio = 0f;
            if (parts.length > 2) {
                try { ratio = Float.parseFloat(parts[2].trim()); } catch (Throwable ignored) { }
            }
            if (Float.isNaN(ratio)) ratio = 0f;
            ratio = Math.max(0f, Math.min(1f, ratio));
            return new int[]{pg, total, Float.floatToIntBits(ratio)};
        } catch (Throwable ignored) {
            return null;
        }
    }

    // ---------- SQLite 底层读写 ----------

    private void loadAllFromDb() {
        if (dbHelper == null) return;
        try {
            SQLiteDatabase db = dbHelper.getReadableDatabase();
            try (Cursor c = db.query(TABLE, null, null, null, null, null, null)) {
                int iHash = c.getColumnIndexOrThrow("hash");
                int iPath = c.getColumnIndexOrThrow("path");
                int iPage = c.getColumnIndexOrThrow("page");
                int iTotal = c.getColumnIndexOrThrow("total");
                int iRatio = c.getColumnIndexOrThrow("ratio");
                int iNch = c.getColumnIndexOrThrow("novel_chapter");
                int iNbk = c.getColumnIndexOrThrow("novel_book");
                int iRt = c.getColumnIndexOrThrow("read_seconds");
                int iOt = c.getColumnIndexOrThrow("open_time");
                int iRead = c.getColumnIndexOrThrow("is_read");
                int iVert = c.getColumnIndexOrThrow("vertical");
                int iRtl = c.getColumnIndexOrThrow("comic_rtl");
                int iBr = c.getColumnIndexOrThrow("brightness");
                int iEnc = c.getColumnIndexOrThrow("txt_encoding");
                int iStyle = c.getColumnIndexOrThrow("novel_style");
                while (c.moveToNext()) {
                    String h = c.getString(iHash);
                    if (h == null || h.isEmpty()) continue;
                    Record r = new Record(h);
                    r.path = c.isNull(iPath) ? null : c.getString(iPath);
                    r.page = c.getInt(iPage);
                    r.total = c.getInt(iTotal);
                    r.ratio = c.getFloat(iRatio);
                    r.novelChapter = c.getInt(iNch);
                    r.novelBook = c.isNull(iNbk) ? null : c.getString(iNbk);
                    r.readSeconds = c.getLong(iRt);
                    r.openTime = c.getLong(iOt);
                    r.read = c.getInt(iRead) != 0;
                    int vert = c.getInt(iVert);
                    r.vertical = vert < 0 ? null : (vert != 0);
                    int rtl = c.getInt(iRtl);
                    r.comicRtl = rtl < 0 ? null : (rtl != 0);
                    float br = c.getFloat(iBr);
                    r.brightness = br < 0f ? null : br;
                    r.txtEncoding = c.isNull(iEnc) ? null : c.getString(iEnc);
                    r.novelStyle = c.isNull(iStyle) ? null : c.getString(iStyle);
                    if (!r.isEmpty()) cache.put(h, r);
                }
            }
        } catch (RuntimeException ignored) {
            // 极端情况下数据库不可用时保留内存缓存兜底，避免崩溃。
        }
    }

    private void persistSingleAsync(String hash, Record snapshot, boolean remove) {
        if (dbHelper == null || io == null) return;
        io.execute(() -> {
            try {
                SQLiteDatabase db = dbHelper.getWritableDatabase();
                if (remove || snapshot == null) {
                    db.delete(TABLE, "hash = ?", new String[]{hash});
                } else {
                    db.insertWithOnConflict(TABLE, null, toValues(snapshot), SQLiteDatabase.CONFLICT_REPLACE);
                }
            } catch (RuntimeException ignored) { }
        });
    }

    private void persistBatchAsync(Map<String, Record> dirty) {
        if (dbHelper == null || io == null || dirty.isEmpty()) return;
        io.execute(() -> persistBatchSync(dirty));
    }

    private boolean persistBatchSync(Map<String, Record> dirty) {
        if (dbHelper == null || dirty.isEmpty()) return true;
        try {
            SQLiteDatabase db = dbHelper.getWritableDatabase();
            db.beginTransaction();
            try {
                for (Map.Entry<String, Record> entry : dirty.entrySet()) {
                    Record r = entry.getValue();
                    if (r == null) {
                        db.delete(TABLE, "hash = ?", new String[]{entry.getKey()});
                    } else {
                        db.insertWithOnConflict(TABLE, null, toValues(r), SQLiteDatabase.CONFLICT_REPLACE);
                    }
                }
                db.setTransactionSuccessful();
                return true;
            } finally {
                db.endTransaction();
            }
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private static ContentValues toValues(Record r) {
        ContentValues cv = new ContentValues(15);
        cv.put("hash", r.hash);
        if (r.path == null) cv.putNull("path"); else cv.put("path", r.path);
        cv.put("page", r.page);
        cv.put("total", r.total);
        cv.put("ratio", r.ratio);
        cv.put("novel_chapter", r.novelChapter);
        if (r.novelBook == null) cv.putNull("novel_book"); else cv.put("novel_book", r.novelBook);
        cv.put("read_seconds", r.readSeconds);
        cv.put("open_time", r.openTime);
        cv.put("is_read", r.read ? 1 : 0);
        cv.put("vertical", r.vertical == null ? -1 : (r.vertical ? 1 : 0));
        cv.put("comic_rtl", r.comicRtl == null ? -1 : (r.comicRtl ? 1 : 0));
        cv.put("brightness", r.brightness == null ? -1f : r.brightness);
        if (r.txtEncoding == null) cv.putNull("txt_encoding"); else cv.put("txt_encoding", r.txtEncoding);
        if (r.novelStyle == null) cv.putNull("novel_style"); else cv.put("novel_style", r.novelStyle);
        return cv;
    }

    private static final class DbHelper extends SQLiteOpenHelper {
        DbHelper(Context context) {
            super(context, DB_NAME, null, DB_VERSION);
        }

        @Override public void onConfigure(SQLiteDatabase db) {
            super.onConfigure(db);
            db.enableWriteAheadLogging();
        }

        @Override public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE + " ("
                    + "hash TEXT PRIMARY KEY NOT NULL,"
                    + "path TEXT,"
                    + "page INTEGER NOT NULL DEFAULT -1,"
                    + "total INTEGER NOT NULL DEFAULT 0,"
                    + "ratio REAL NOT NULL DEFAULT 0,"
                    + "novel_chapter INTEGER NOT NULL DEFAULT -1,"
                    + "novel_book TEXT,"
                    + "read_seconds INTEGER NOT NULL DEFAULT 0,"
                    + "open_time INTEGER NOT NULL DEFAULT 0,"
                    + "is_read INTEGER NOT NULL DEFAULT 0,"
                    + "vertical INTEGER NOT NULL DEFAULT -1,"
                    + "comic_rtl INTEGER NOT NULL DEFAULT -1,"
                    + "brightness REAL NOT NULL DEFAULT -1,"
                    + "txt_encoding TEXT,"
                    + "novel_style TEXT"
                    + ")");
        }

        @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
            // v1 初版，后续升级按版本号增量 ALTER TABLE。
        }
    }
}
