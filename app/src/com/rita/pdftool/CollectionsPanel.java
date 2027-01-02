package com.rita.pdftool;

import android.app.AlertDialog;
import android.content.Context;
import android.net.Uri;
import android.widget.EditText;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Only references are edited. Opening a reference still uses the existing readers and file grants. */
final class CollectionsPanel {
    static final String ACTION = "加入收藏夹…";
    static final String BACKUP = "collections";
    private static final String STORE = VideoHistory.COLLECTIONS;
    private final MainActivity host;
    private final CollectionList data;

    CollectionsPanel(MainActivity host) {
        this.host = host;
        data = load(host);
    }
    private static CollectionList load(Context ctx) {
        String text = ctx.getSharedPreferences(STORE,0).getString("lists", null);
        if (text != null) try { return parse(new JSONArray(text), Integer.MAX_VALUE); }
        catch (JSONException e) { throw new IllegalStateException("无法读取收藏夹", e); }
        CollectionList list = new CollectionList();
        list.create(CollectionList.LATER);
        return list;
    }
    static JSONArray export(Context ctx) throws JSONException { return encode(load(ctx)); }

    private static JSONArray encode(CollectionList lists) throws JSONException {
        JSONArray rows = new JSONArray();
        for (String name : lists.folders.keySet()) rows.put(new JSONObject()
                .put("name", name).put("items", new JSONArray(lists.folders.get(name))));
        return rows;
    }

    static CollectionList parse(JSONArray rows) throws JSONException { return parse(rows, 50000); }
    private static CollectionList parse(JSONArray rows, int limit) throws JSONException {
        CollectionList list = new CollectionList();
        if (rows == null) return list;
        int count = 0;
        for (int i=0; i<rows.length(); i++) {
            JSONObject item = rows.getJSONObject(i);
            String name = item.getString("name").trim();
            if (!list.create(name)) throw new JSONException("收藏夹名称无效");
            JSONArray files = item.getJSONArray("items");
            for (int j=0; j<files.length(); j++) {
                String value = files.getString(j);
                if (value.length() < 3 || value.charAt(1) != ':' || ++count > limit)
                    throw new JSONException("收藏夹条目无效");
                String target = value.substring(2);
                int kind = value.charAt(0)-'0';
                if (kind < 0 || kind > 3 || (kind == 3 ? !target.startsWith("content://") && !target.startsWith("file:///")
                        : !target.startsWith("/") || target.contains("/../") || Prefs.isTransientPath(target)))
                    throw new JSONException("收藏夹路径无效");
                list.folders.get(name).add(value);
            }
        }
        return list;
    }

    static synchronized void merge(Context ctx, CollectionList imported) throws JSONException {
        if (imported.folders.isEmpty()) return;
        CollectionList existing = load(ctx);
        existing.merge(imported);
        persist(ctx,existing);
    }
    private static void persist(Context ctx, CollectionList lists) throws JSONException {
        android.content.SharedPreferences prefs = ctx.getSharedPreferences(STORE,0);
        android.content.SharedPreferences.Editor edit = prefs.edit().putString("lists", encode(lists).toString());
        java.util.Set<String> grants = new java.util.HashSet<>();
        for (java.util.Set<String> items : lists.folders.values()) for (String ref : items) {
            if (!ref.startsWith("3:content://")) continue;
            Uri uri = Uri.parse(ref.substring(2));
            if (VideoHistory.isDocument(uri)) grants.add("grant." + VideoHistory.grantFor(uri));
        }
        List<Uri> removed = new ArrayList<>();
        for (String key : prefs.getAll().keySet()) if (key.startsWith("grant.") && !grants.contains(key)) {
            removed.add(Uri.parse(key.substring(6)));
            edit.remove(key);
        }
        for (String key : grants) edit.putBoolean(key,true);
        edit.apply();
        if (!removed.isEmpty()) {
            VideoHistory history = new VideoHistory(ctx);
            for (Uri uri : removed) history.releaseGrantIfUnused(uri);
        }
    }
    private void save() {
        try { persist(host,data); }
        catch (JSONException e) { host.toast("收藏夹未保存"); }
    }
    static String ref(int kind, String target) { return kind + ":" + target; }
    static void add(Context ctx, int kind, String value) {
        addFiles(ctx, kind, Collections.singletonList(value));
    }
    static void addFiles(Context ctx, int kind, java.util.Collection<String> items) {
        List<String> refs = new ArrayList<>();
        for (String value : items) if (value != null && (kind == 3 || !Prefs.isTransientPath(value)))
            refs.add(ref(kind, value));
        if (refs.isEmpty()) { ((MainActivity)ctx).toast("请先选择本地文件"); return; }
        new CollectionsPanel((MainActivity)ctx).choose(null,refs,true);
    }
    private void editName(String old, Consumer<String> next) {
        EditText input = new EditText(host);
        input.setSingleLine(true);
        input.setHint("收藏夹名称");
        input.setTextColor(Palette.textMain(host));
        input.setHintTextColor(Palette.textSub(host));
        if (old != null) { input.setText(old); input.selectAll(); }
        AlertDialog dialog = AppDialogs.builder(host).setTitle(old==null ? "新建收藏夹" : "重命名收藏夹")
                .setView(input).setNegativeButton("取消", null).setPositiveButton("确定",null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String name = input.getText().toString().trim();
            if (!(old == null ? data.create(name) : data.rename(old,name))) {
                input.setError("请使用不重复的 1–64 字名称"); return;
            }
            save(); dialog.dismiss(); next.accept(name);
        });
    }

    void choose(String from, List<String> refs, boolean copy) {
        List<String> destinations = new ArrayList<>(data.folders.keySet());
        destinations.remove(from);
        List<String> labels = new ArrayList<>();
        for (String name : destinations) labels.add(name + "  ·  " + visible(name).size());
        labels.add("＋ 新建收藏夹");
        Consumer<String> add = name -> {
            if (from == null) {
                VideoHistory history = new VideoHistory(host);
                java.util.Set<Uri> retained = new java.util.HashSet<>();
                for (String ref : refs) {
                    if (!ref.startsWith("3:content://")) continue;
                    Uri uri = Uri.parse(ref.substring(2));
                    if (!VideoHistory.isDocument(uri) || (retained.add(VideoHistory.grantFor(uri)) && !history.retain(uri))) {
                        host.toast("请先重新授权视频目录或原文件");
                        return;
                    }
                }
            }
            int before = data.folders.get(name).size();
            data.move(from,name,refs,copy);
            save();
            int added = data.folders.get(name).size()-before;
            host.toast(added == 0 ? "目标收藏夹已包含所选内容" : "已加入「" + name + "」" + added + " 项");
            if (from != null) show(from);
        };
        AppDialogs.builder(host).setTitle((copy ? "加入收藏夹" : "移动到收藏夹") + " · " + refs.size() + " 项")
                .setItems(labels.toArray(new String[0]), (d,i) -> {
                    if (i == destinations.size()) editName(null,add);
                    else add.accept(destinations.get(i));
                }).setNegativeButton("取消",null).show();
    }

    void showAll() {
        List<String> names = new ArrayList<>(data.folders.keySet());
        List<String> labels = new ArrayList<>();
        for (String name : names) labels.add(name + "  ·  " + visible(name).size() + " 项");
        AlertDialog.Builder b = AppDialogs.builder(host).setTitle("我的收藏夹")
                .setPositiveButton("新建", (d,i) -> editName(null, this::show)).setNegativeButton("关闭", null);
        if (names.isEmpty()) b.setMessage("新建收藏夹后，长按书籍或视频即可加入。");
        else b.setItems(labels.toArray(new String[0]), (d,i) -> show(names.get(i)));
        b.show();
    }

    static String display(String ref) {
        String path = ref.substring(2);
        if (ref.startsWith("3:")) path = Uri.decode(path);
        return LibraryInventory.TYPES[ref.charAt(0)-'0'] + " · " + new File(path).getName();
    }
    static void open(MainActivity host, String ref) {
        String value = ref.substring(2);
        int kind = ref.charAt(0)-'0';
        if (kind == 3) {
            Uri uri = Uri.parse(value);
            if (VideoHistory.isLocalFile(uri) || VideoHistory.isDocument(uri))
                VideoActivity.open(host,uri,VideoDirectory.parentOf(uri));
            else host.toast("无法打开视频，请重新选择原件");
            return;
        }
        if (!new File(value).exists()) { host.offerRelocate(value, kind); return; }
        if (kind == Prefs.SCOPE_NOVEL) host.openNovel(value);
        else host.openPdf(value);
    }

    private List<String> visible(String name) {
        List<String> refs = new ArrayList<>(data.folders.get(name));
        if (PrivacyScope.current.locked) refs.removeIf(ref -> ref.startsWith("3:")
                ? LocalDocuments.hidden(Uri.parse(ref.substring(2))) : PrivacyScope.hidden(ref.substring(2)));
        return refs;
    }

    private void show(String name) {
        List<String> refs = visible(name);
        String[] labels = new String[refs.size()];
        for (int i=0;i<labels.length;i++) labels[i] = display(refs.get(i));
        AlertDialog.Builder b = AppDialogs.builder(host).setTitle(name + " · " + labels.length)
                .setNegativeButton("返回", (d,i) -> showAll())
                .setNeutralButton("管理", (d,i) -> manage(name,refs,labels));
        if (refs.isEmpty()) b.setMessage("长按书籍或视频，选择「加入收藏夹」。支持同一文件加入多个收藏夹。");
        else b.setItems(labels,(d,i) -> open(host,refs.get(i)));
        AlertDialog dialog = b.show();
        if (!refs.isEmpty()) dialog.getListView().setOnItemLongClickListener((parent,row,i,id) -> {
            dialog.dismiss();
            String ref = refs.get(i);
            AppDialogs.builder(host).setTitle(labels[i]).setItems(new String[]{"移到顶部","上移","下移","复制到其他收藏夹","移到其他收藏夹","从收藏夹移除","查看路径"},
                    (d,which) -> {
                        if (which==3 || which==4) { choose(name,Collections.singletonList(ref), which==3); return; }
                        if (which==6) {
                            AppDialogs.builder(host).setTitle("原文件").setMessage(ref.substring(2))
                                    .setPositiveButton("返回",(x,y) -> show(name)).show(); return;
                        }
                        if (which==5) data.folders.get(name).remove(ref);
                        else {
                            int target = which == 0 ? 0 : which == 1 ? i - 1 : i + 1;
                            if (target >= 0 && target < refs.size())
                                data.reorder(name,ref,new ArrayList<>(data.folders.get(name)).indexOf(refs.get(target)));
                        }
                        save(); show(name);
                    }).setNegativeButton("取消",(d,w)->show(name)).show();
            return true;
        });
    }

    private void manage(String name,List<String> refs,String[] labels) {
        AppDialogs.builder(host).setTitle("管理「" + name + "」").setItems(
                new String[]{"重命名", "多选移动或移除", "删除收藏夹"}, (d,i) -> {
                    if (i==0) { editName(name,this::show); return; }
                    if (i==2) {
                        if (refs.size() != data.folders.get(name).size()) { host.promptPrivateFolders(); return; }
                        AppDialogs.builder(host).setTitle("删除收藏夹？").setMessage("移除「" + name + "」中的引用，原文件、其他收藏夹和进度都保留。")
                                .setPositiveButton("删除收藏夹",(x,y)-> { data.folders.remove(name); save(); showAll(); })
                                .setNegativeButton("取消",null).show(); return;
                    }
                    Set<String> chosen = new java.util.LinkedHashSet<>();
                    AppDialogs.builder(host).setTitle("选择条目").setMultiChoiceItems(labels,null,
                            (x,n,yes) -> { if (yes) chosen.add(refs.get(n)); else chosen.remove(refs.get(n)); })
                            .setPositiveButton("移动",(x,y) -> {
                                if (!chosen.isEmpty()) choose(name,new ArrayList<>(chosen),false); else show(name);
                            }).setNeutralButton("仅移除引用",(x,y) -> {
                                data.folders.get(name).removeAll(chosen); save(); show(name);
                            }).setNegativeButton("取消",null).show();
                }).setNegativeButton("取消",null).show();
    }
}
