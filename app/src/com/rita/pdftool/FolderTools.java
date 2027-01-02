package com.rita.pdftool;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import com.rita.pdftool.VideoDirectory.Child;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.BiConsumer;

/** Folder commands act on the displayed library group, never walk beyond the user's selection. */
final class FolderTools {
    static final String MANAGE = "管理目录与批量操作";
    static final String THROUGH = "将本项及此前全部标为完成…";
    private final MainActivity host;
    private final int kind;
    private final String path;
    private final SharedPreferences store;
    private final List<String> files;
    private final String key;
    private final Runnable changed;
    private final VideoHistory video;

    private static SharedPreferences options(Context c) {
        return c.getSharedPreferences("shelf_folders",0);
    }
    static int order(Context c, int kind, String path, int fallback) {
        return path == null ? fallback : options(c).getInt("order."+kind+":"+path, fallback);
    }

    static void setCover(Context c,int kind,String path,String file) {
        options(c).edit().putString("cover."+kind+":"+path,file).apply();
    }

    static String cover(Context c,int kind,String folder) {
        return options(c).getString("cover."+kind+":"+folder,null);
    }

    static int bookOrder(String path, int kind) {
        return order(Prefs.appContext(), kind, new File(path).getParent(), Util.sortModeForScope(kind));
    }

    static File adjacent(String path, boolean forward, int kind) {
        return Util.siblingBook(path, forward, kind, bookOrder(path, kind),
                file -> !Prefs.isExcluded(file.getAbsolutePath(), kind));
    }

    static boolean pinned(Context c, int kind,String path) {
        return options(c).getBoolean("pin."+kind+":"+path,false);
    }

    static void pinFirst(Context c,int kind,List<PdfGrouping.Group> groups) {
        if (groups.size() < 2) return;
        SharedPreferences prefs = options(c);
        Collections.sort(groups, (a,b) -> Boolean.compare(prefs.getBoolean("pin."+kind+":"+b.path,false),
                prefs.getBoolean("pin."+kind+":"+a.path,false)));
    }

    private FolderTools(MainActivity host,int kind,String path,List<String> files,Runnable changed) {
        this.host=host; this.kind=kind; this.path=path; this.files=files; this.changed=changed;
        this.key=kind+":"+path; store=options(host);
        video=kind==3 ? new VideoHistory(host) : null;
    }

    static void books(Context c,int kind,String folder,List<File> files,Runnable changed) {
        List<File> sorted=new ArrayList<>(files);
        Util.sortScopedBooks(sorted,kind,order(c,kind,folder,Util.sortModeForScope(kind)));
        List<String> paths=new ArrayList<>();
        for (File f: sorted) paths.add(f.getAbsolutePath());
        new FolderTools((MainActivity)c,kind,folder,paths,changed).menu();
    }

    static void through(Context c,int kind,String path) {
        MainActivity host=(MainActivity)c;
        String parent=new File(path).getParent();
        int mode=order(c,kind,parent,Util.sortModeForScope(kind));
        new Thread(() -> {
            List<File> books=Util.listSiblingBooks(path,kind,mode, f -> !Prefs.isExcluded(f.getAbsolutePath(),kind));
            List<String> paths=new ArrayList<>();
            for (File f: books) paths.add(f.getAbsolutePath());
            host.runOnUiThread(() -> {
                if (!host.isFinishing() && !host.isDestroyed())
                    new FolderTools(host,kind,parent,paths,host::refreshReadingRoom).until(path);
            });
        },"folder-before").start();
    }

    static void videos(MainActivity host,Uri folder,Uri through,Runnable changed) {
        if (folder==null) { host.toast("请先从视频库打开目录"); return; }
        int sort=order(host,3,folder.toString(),new VideoPrefs(host).sort());
        new Thread(() -> {
            List<String> paths=new ArrayList<>();
            try {
                List<Child> children=VideoDirectory.children(host,folder,new VideoFolderBlocks(host).entries(),
                        () -> Thread.currentThread().isInterrupted());
                children.removeIf(e -> e.folder);
                children.sort((a,b) -> VideoDirectory.compareVideos(a.name,a.modified,a.bytes,b.name,b.modified,b.bytes,sort));
                for (Child child:children) paths.add(child.uri.toString());
            } catch (java.io.IOException | RuntimeException ignored) { paths.clear(); }
            host.runOnUiThread(() -> {
                if (host.isDestroyed() || host.isFinishing()) return;
                FolderTools tools = new FolderTools(host,3,folder.toString(),paths,changed);
                if (through==null) tools.menu(); else tools.until(through.toString());
            });
        },"video-folder-actions").start();
    }

    private void until(String target) {
        int i=files.indexOf(target);
        if (i<0) { host.toast("当前目录找不到此文件"); return; }
        confirm(new ArrayList<>(files.subList(0,i+1)),true);
    }
    private String name(String value) {
        return new File(kind==3 ? Uri.decode(value) : value).getName();
    }
    private void menu() {
        boolean pinned=store.getBoolean("pin."+key,false);
        String[] labels={"打开第一项未完成内容","打开最近阅读或观看","全部标为完成…","全部重置为未读或未看…",
                "全部加入收藏夹","本目录独立排序", pinned ? "取消目录置顶" : "置顶并加入首页常用目录","指定目录封面"};
        AppDialogs.builder(host).setTitle(name(path)+" · "+files.size()+" 项").setItems(labels,(d,i) -> {
            if (i==6) {
                store.edit().putBoolean("pin."+key,!pinned).apply();
                host.toast(pinned ? "已取消置顶" : "已置顶，可在首页常用目录打开");
                changed.run(); return;
            }
            if (i==5) { sort(); return; }
            if (files.isEmpty()) { host.toast("没有可用的文件"); return; }
            if (i==0 || i==1) openMatch(i==1);
            if (i==2 || i==3) confirm(files,i==2);
            if (i==4) CollectionsPanel.addFiles(host,kind,files);
            if (i==7) {
                List<String> names=new ArrayList<>();
                for (String value:files) names.add(name(value));
                AppDialogs.builder(host).setTitle("选择封面来源").setItems(names.toArray(new String[0]),(x,n) -> {
                    store.edit().putString("cover."+key,files.get(n)).apply();
                    changed.run();
                }).setNeutralButton("恢复默认",(x,n)-> {store.edit().remove("cover."+key).apply(); changed.run();})
                        .setNegativeButton("取消",null).show();
            }
        }).setNegativeButton("取消",null).show();
    }

    private void sort() {
        String[][] labels={{"名称","修改时间","大小","最近阅读"},{"名称","大小","修改时间"},
                {"名称","修改时间","格式"},{"名称","修改时间","格式","大小"}};
        AppDialogs.builder(host).setTitle("目录排序").setSingleChoiceItems(labels[kind],store.getInt("order."+key,-1),
                (d,i) -> { store.edit().putInt("order."+key,i).apply(); d.dismiss(); changed.run(); })
                .setNeutralButton("跟随书库",(d,i) -> {store.edit().remove("order."+key).apply(); changed.run();})
                .setNegativeButton("取消",null).show();
    }

    private void openMatch(boolean recent) {
        new Thread(() -> {
            long latest=0;
            String found=null;
            for (String file:files) {
                if (recent) {
                    long stamp=kind==3 ? video.openedAt(Uri.parse(file)) : Prefs.getOpenTime(file);
                    if (stamp>latest) {latest=stamp;found=file;}
                } else {
                    boolean done;
                    if (kind==3) {
                        VideoHistory.Entry pos=video.progressOf(Uri.parse(file)); done=pos!=null && pos.finished;
                    } else if (kind==2) {
                        Prefs.NovelPosition pos=Prefs.getNovelPosition(file); done=pos!=null && pos.finished;
                    } else {
                        Prefs.Progress pos=Prefs.getProgress(file); done=pos!=null && pos.finished();
                    }
                    if (!done) {found=file;break;}
                }
            }
            String target=found;
            host.runOnUiThread(() -> {
                if (host.isFinishing() || host.isDestroyed()) return;
                if (target==null) host.toast(recent ? "没有打开记录" : "全部已完成");
                else if (kind==3) VideoActivity.open(host,Uri.parse(target),Uri.parse(path));
                else CollectionsPanel.open(host,CollectionsPanel.ref(kind,target));
            });
        },"folder-position").start();
    }
    private void confirm(List<String> list,boolean complete) {
        String verb=complete ? "标为完成" : "重置进度";
        AppDialogs.builder(host).setTitle(verb+" · "+list.size()+" 项？")
                .setMessage(Uri.decode(path)+"\n\n从 "+name(list.get(0))+"\n至 "+name(list.get(list.size()-1))
                        +"\n\n按当前目录排序覆盖这些文件的观看或阅读进度。原文件不变，无法批量撤销。")
                .setNegativeButton("取消",null).setPositiveButton(verb,(d,i) -> {
                    host.toast("正在处理 "+list.size()+" 项");
                    new Thread(() -> {
                        try {
                            applyChanges(list, complete);
                        } catch (RuntimeException failed) {
                            host.runOnUiThread(() -> {
                                if (host.isFinishing() || host.isDestroyed()) return;
                                host.toast("未能处理全部进度，请检查可用空间后重试");
                                changed.run();
                            });
                            return;
                        }
                        host.runOnUiThread(() -> {
                            if (host.isFinishing() || host.isDestroyed()) return;
                            host.toast("已处理 "+list.size()+" 项"); changed.run();
                        });
                    },"folder-mark").start();
                }).show();
    }

    private void applyChanges(List<String> list, boolean complete) {
        if (complete && kind<2) {
            List<File> books=new ArrayList<>();
            for (String f:list) books.add(new File(f));
            Prefs.markPdfsFinished(books);
        } else for (String f:list) {
            if (kind==3) {
                Uri uri=Uri.parse(f);
                if (complete) video.markFinished(uri,name(f),Uri.parse(path));
                else video.resetProgress(uri);
            } else if (complete) Prefs.markNovelFinished(f);
            else { Prefs.removeProgress(f); Prefs.unmarkRead(f); }
        }
    }

    static void shortcut(MainActivity host, BiConsumer<String,Runnable> add) {
        List<String> keys=new ArrayList<>();
        SharedPreferences prefs=options(host);
        for (String key : prefs.getAll().keySet()) {
            if (key.startsWith("pin.") && Boolean.TRUE.equals(prefs.getBoolean(key,false))) keys.add(key.substring(4));
        }
        if (keys.isEmpty()) return;
        Collections.sort(keys);
        add.accept("常用目录 · "+keys.size(),() -> {
            List<String> names=new ArrayList<>();
            for (String key: keys) names.add(CollectionsPanel.display(key));
            AppDialogs.builder(host).setTitle("常用目录").setItems(names.toArray(new String[0]),(d,i) -> {
                String key=keys.get(i), path=key.substring(2);
                int kind=key.charAt(0)-'0';
                if (kind==3) { videos(host,Uri.parse(path),null,host::refreshReadingRoom); return; }
                new Thread(() -> {
                    List<File> files=Util.listSiblingBooks(new File(path,"_").getAbsolutePath(),kind,0,
                            f -> !Prefs.isExcluded(f.getAbsolutePath(),kind));
                    host.runOnUiThread(() -> {
                        if (!host.isDestroyed() && !host.isFinishing()) books(host,kind,path,files,host::refreshReadingRoom);
                    });
                },"pinned-folder").start();
            }).setNegativeButton("关闭",null).show();
        });
    }
}
