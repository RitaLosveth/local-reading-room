package com.rita.pdftool;

import android.app.AlertDialog;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.net.Uri;
import com.rita.pdftool.LibraryCheck.Entry;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;

/** Keep first-seen dates, never copies of library files. Only display currently accessible entries. */
final class LibraryArrivals {
    private final MainActivity host;
    private final Map<Entry,Long> times = new HashMap<>();
    private final List<Entry> added = new ArrayList<>();
    private LibraryInventory inventory;
    private long latest, previousScan, thisScan;
    private boolean baseline, partial, unread;
    private int period = 2, kind = -1;
    private static final int[] DAYS = {1,3,7,30,0,-1,-2};
    private static final String[] PERIODS = {"今天", "近 3 天", "近 7 天", "近 30 天", "最近一次有新增的扫描", "本次扫描", "上次扫描"};

    LibraryArrivals(MainActivity host) { this.host = host; }

    private static final class Db extends SQLiteOpenHelper {
        Db(Context c) { super(c.getApplicationContext(), "library_arrivals.db", null, 1); }
        @Override public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE first_seen (ref TEXT PRIMARY KEY, stamp INTEGER NOT NULL)");
        }
        @Override public void onUpgrade(SQLiteDatabase db,int oldVersion,int newVersion) { }
    }

    private static String key(Entry e) {
        return e.kind + ":" + Prefs.keyOf(e.kind == 3 ? LibraryInventory.videoKey(LibraryInventory.videoUri(e)) : e.path);
    }

    private static synchronized void record(Context context, LibraryInventory scan, LibraryArrivals result) {
        long now = System.currentTimeMillis();
        boolean allFiles = Util.hasAllFiles(context);
        boolean video = allFiles || VideoHistory.isDocument(new VideoHistory(context).tree());
        if (!video && !allFiles) return;
        try (Db helper = new Db(context)) {
            SQLiteDatabase db = helper.getWritableDatabase();
            db.beginTransaction();
            try {
                Map<String,Long> known = new HashMap<>();
                try (Cursor c = db.rawQuery("SELECT ref,stamp FROM first_seen", null)) {
                    while (c.moveToNext()) known.put(c.getString(0), c.getLong(1));
                }
                boolean booksReady = known.containsKey("books");
                boolean videosReady = known.containsKey("videos");
                boolean complete = !scan.limited && scan.failed == 0;
                if (result != null) {
                    result.previousScan = known.getOrDefault("scanned", -1L);
                    result.thisScan = now;
                    result.baseline = (!booksReady && allFiles) || (!videosReady && video);
                    result.partial = !complete || scan.needsAccess;
                }
                String insert = "INSERT OR IGNORE INTO first_seen(ref,stamp) VALUES(?,?)";
                java.util.Set<String> seenFolders = new java.util.HashSet<>();
                for (Entry e : scan.files) {
                    if (Thread.currentThread().isInterrupted()) throw new CancellationException();
                    String ref = key(e);
                    Long previous = known.get(ref);
                    Uri parent = scan.parents.get(e.identity);
                    String dir = parent == null ? new File(e.path).getParent() : parent.toString();
                    String folder = (e.kind == 3 ? videosReady : booksReady) ? "" : "dir." + e.kind + "." + Prefs.keyOf(String.valueOf(dir));
                    boolean ready = (e.kind == 3 ? videosReady : booksReady) || known.containsKey(folder);
                    long first = ArrivalWindow.first(previous, ready, now);
                    if (!complete && !ready && seenFolders.add(folder)) db.execSQL(insert,new Object[]{folder,0});
                    if (previous == null) db.execSQL(insert,new Object[]{ref,first});
                    if (result == null || first == 0) continue;
                    result.added.add(e);
                    result.times.put(e,first);
                    result.latest = Math.max(result.latest, first);
                }
                db.execSQL("INSERT OR REPLACE INTO first_seen(ref,stamp) VALUES('scanned',?)", new Object[]{now});
                if (complete) {
                    if (allFiles && !booksReady) db.execSQL(insert, new Object[]{"books",0});
                    if (video && !videosReady) db.execSQL(insert, new Object[]{"videos",0});
                }
                if (Thread.currentThread().isInterrupted()) throw new CancellationException();
                db.setTransactionSuccessful();
            } finally { db.endTransaction(); }
        }
    }

    static void capture(Context c, LibraryInventory inventory) {
        try { record(c, inventory, null); }
        catch (android.database.sqlite.SQLiteException ignored) { /* Keep smart library usable on low storage. */ }
    }

    void show() {
        AlertDialog busy = AppDialogs.builder(host).setTitle("最近新增")
                .setMessage("正在核对已授权目录，首次扫描将建立基线…")
                .setNegativeButton("取消",null).show();
        Thread worker = new Thread(() -> {
            try {
                inventory = new LibraryInventory(host, new LibraryCheck.Monitor() {
                    public boolean cancelled() { return Thread.currentThread().isInterrupted(); }
                    public void progress(String name,int index,int count) { }
                });
                inventory.scan(false);
                record(host, inventory, this);
                added.sort((a,b) -> Long.compare(times.get(b),times.get(a)));
                host.runOnUiThread(() -> {
                    if (!busy.isShowing() || host.isFinishing() || host.isDestroyed()) return;
                    busy.dismiss();
                    if (inventory.needsAccess && inventory.files.isEmpty()) host.toast("请先授权要扫描的目录");
                    else overview();
                });
            } catch (CancellationException cancelled) { /* Closing the dialog cancels the scan. */ }
            catch (RuntimeException failed) {
                host.runOnUiThread(() -> {
                    if (!busy.isShowing() || host.isDestroyed()) return;
                    busy.dismiss(); host.toast("无法读取新增记录，请检查目录授权和可用空间");
                });
            }
        }, "library-arrivals");
        busy.setOnDismissListener(d -> worker.interrupt());
        worker.start();
    }

    private List<Entry> visible() {
        int window = DAYS[period];
        long cutoff = window <= 0 ? latest : ArrivalWindow.cutoff(System.currentTimeMillis(), window);
        long exact = window == -1 ? thisScan : previousScan;
        List<Entry> result = new ArrayList<>();
        for (Entry e : added) if ((window < 0 ? times.get(e) == exact : times.get(e) >= cutoff) && (!unread || e.unread)
                && (kind == -1 || e.kind == kind)) result.add(e);
        return result;
    }

    private void overview() {
        kind = -1;
        List<Entry> files = visible();
        int[] counts = new int[4];
        for (Entry e : files) counts[e.kind]++;
        String[] rows = new String[7];
        rows[0] = "时间 · " + PERIODS[period] + "  ›";
        rows[1] = (unread ? "✓ " : "") + "只看未打开";
        rows[2] = "全部目录 · " + files.size();
        for (int k=0;k<4;k++) rows[k+3] = LibraryInventory.TYPES[k] + " · " + counts[k];
        String title = baseline && added.isEmpty() ? "首次扫描 · 已有文件作为基线" : "最近新增 · " + files.size() + " 项";
        if (partial) title += "（部分目录）";
        AppDialogs.builder(host).setTitle(title).setItems(rows,(d,i) -> {
            if (i==0) AppDialogs.builder(host).setTitle("按首次发现时间").setItems(PERIODS,(x,y) -> {
                period = y; overview();
            }).setNegativeButton("返回",(x,y)->overview()).show();
            else if (i==1) { unread = !unread; overview(); }
            else { kind = i-3; folders(); }
        }).setNegativeButton("关闭", null).show();
    }

    private void folders() {
        Map<String,List<Entry>> byFolder = new LinkedHashMap<>();
        for (Entry e : visible()) {
            Uri uri = inventory.parents.get(e.identity);
            String dir = uri == null ? new File(e.path).getParent() : Uri.decode(uri.toString());
            if (dir == null) dir = "其他";
            byFolder.computeIfAbsent(dir, ignored -> new ArrayList<>()).add(e);
        }
        List<String> keys = new ArrayList<>(byFolder.keySet());
        List<String> rows = new ArrayList<>();
        for (String key : keys) rows.add(byFolder.get(key).size() + " 项 · " + key);
        AlertDialog.Builder dialog = AppDialogs.builder(host).setTitle("按目录查看 · " + PERIODS[period])
                .setNegativeButton("返回",(d,i)->overview());
        if (keys.isEmpty()) dialog.setMessage("此范围没有新增文件。");
        else dialog.setItems(rows.toArray(new String[0]),(d,i) -> files(byFolder.get(keys.get(i))));
        dialog.show();
    }

    private String ref(Entry e) {
        return CollectionsPanel.ref(e.kind, e.kind==3 ? LibraryInventory.videoUri(e).toString() : e.path);
    }

    private void files(List<Entry> group) {
        String[] rows = new String[group.size()];
        for (int i=0;i<rows.length;i++) {
            Entry e = group.get(i);
            rows[i] = e.name + "\n" + android.text.format.DateFormat.format("MM-dd HH:mm", times.get(e))
                    + " · " + (e.unread ? "未打开" : e.progress);
        }
        AppDialogs.builder(host).setTitle("新增 " + rows.length + " 项").setItems(rows,(d,i) -> {
            Entry entry = group.get(i);
            if (entry.kind == 3) VideoActivity.open(host, LibraryInventory.videoUri(entry), inventory.parents.get(entry.identity));
            else CollectionsPanel.open(host,ref(entry));
        }).setNegativeButton("返回",(d,i)->folders()).setNeutralButton("全部加入收藏夹",(d,i)->{
            List<String> values = new ArrayList<>();
            for (Entry e : group) values.add(ref(e));
            new CollectionsPanel(host).choose(null,values,true);
        }).show();
    }
}
