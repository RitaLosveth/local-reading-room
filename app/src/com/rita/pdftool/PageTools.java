package com.rita.pdftool;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.pdf.PdfDocument;
import android.net.Uri;
import android.widget.EditText;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

final class PageTools {
    static final int OUTPUT=8640;
    private final PdfActivity host;
    private final String path,key;
    private final int page,total;
    private final SharedPreferences prefs;

    static SharedPreferences prefs(Context c) {return c.getSharedPreferences("page_options",0);}
    PageTools(PdfActivity host) {
        this.host=host;
        path=host.path;
        key=Prefs.keyOf(path);
        page=host.pdfView.getCurrentPage();
        total=host.pdfView.getPageCount();
        prefs=prefs(host);
    }
    void menu() {
        if (path==null || total<=0 || !path.equals(host.path)) return;
        host.pdfView.setAutoReading(false);
        List<String> choices=new ArrayList<>();
        List<Runnable> actions=new ArrayList<>();
        choices.add("双页、切割与旋转阅读");
        actions.add(() -> new SpreadReader(host).show());
        choices.add("多选页面 · 长按缩略图");
        actions.add(() -> ReaderDialogs.showPageBrowser(host));
        choices.add("保存当前页为图片");
        actions.add(() -> confirmImages(Collections.singleton(page)));
        choices.add("按页码批量保存图片");
        actions.add(() -> range(false));
        if (!host.isComicDocument()) {
            choices.add("导出单页或范围为图片型 PDF");
            actions.add(() -> range(true));
            choices.add("选择和复制本页文字");
            actions.add(() -> PdfTextSearch.selectPage(host,false));
            choices.add("离线识别本页 · 简体中文和英文");
            actions.add(() -> PdfTextSearch.selectPage(host,true));
        }
        if (host.canSavePageOptions()) {
            choices.add("重要页 · 标记与跳转");
            actions.add(this::bookmarks);
            choices.add("将当前页设为封面");
            actions.add(() -> cover(page));
        }
        choices.add("阅读预加载 · "+levels()[prefs.getInt("preload",0)]);
        actions.add(() -> AppDialogs.builder(host).setTitle("预加载 · PDF 与漫画")
                .setSingleChoiceItems(levels(),prefs.getInt("preload",0),(d,n) -> {
                    prefs.edit().putInt("preload",n).apply();
                    host.pdfView.refreshPreload();
                    d.dismiss();
                }).setNegativeButton("取消",null).show());
        AppDialogs.builder(host).setTitle("页面工具 · 第 "+(page+1)+" 页")
                .setItems(choices.toArray(new String[0]),(d,i) -> actions.get(i).run())
                .setNegativeButton("关闭",null).show();
    }
    private String[] levels() {return new String[]{"按设备自动","仅当前","相邻 1 页","相邻 2 页","相邻 3 页"};}
    static int preload(Context c) {
        int mode=prefs(c).getInt("preload",0);
        if (mode==0) {
            android.app.ActivityManager am=(android.app.ActivityManager)c.getSystemService(Context.ACTIVITY_SERVICE);
            return am!=null && (am.isLowRamDevice() || am.getMemoryClass()<192) ? 1 : 2;
        }
        return Math.max(0,Math.min(3,mode-1));
    }
    private void bookmarks() {
        Set<String> saved=new java.util.HashSet<>(prefs.getStringSet("marks."+key,Collections.emptySet()));
        TreeSet<Integer> numbers=new TreeSet<>();
        for (String s:saved) try {
            int n=Integer.parseInt(s);
            if (n>=0 && n<total) numbers.add(n);
        } catch (NumberFormatException ignored) { }
        List<Integer> list=new ArrayList<>(numbers);
        List<String> labels=new ArrayList<>();
        String current=Integer.toString(page);
        labels.add((saved.contains(current) ? "取消标记" : "标为重要页")+" · 第 "+(page+1)+" 页");
        for (int n:list) labels.add("跳到第 "+(n+1)+" 页");
        AppDialogs.builder(host).setTitle("重要页 · "+list.size()).setItems(labels.toArray(new String[0]),(d,i) -> {
            if (!path.equals(host.path)) return;
            if (i>0) { host.jumpWithReturn(list.get(i-1)); return; }
            if (!saved.remove(current)) saved.add(current);
            prefs.edit().putStringSet("marks."+key,saved).apply();
            bookmarks();
        }).setNegativeButton("完成",null).show();
    }

    static int coverIndex(Context context,String path) {
        if (context==null || path==null) return -1;
        return prefs(context).getInt("cover."+Prefs.keyOf(path),-1);
    }
    void cover(int index) {
        if (!host.canSavePageOptions() || !path.equals(host.path)) { host.toast("临时打开不支持设置封面"); return; }
        int kind=host.isComicDocument() ? Prefs.SCOPE_COMIC : Prefs.SCOPE_PDF;
        String parent=new File(path).getParent();
        AppDialogs.builder(host).setTitle("第 "+(index+1)+" 页作为封面")
                .setItems(new String[]{"本书封面","本书和所在文件夹封面","本书恢复默认封面"},(d,i) -> {
                    if (i==2) prefs.edit().remove("cover."+key).apply();
                    else prefs.edit().putInt("cover."+key,index).apply();
                    if (i==1 && parent!=null) FolderTools.setCover(host,kind,parent,path);
                    ThumbLoader.coverChanged(path);
                    host.toast("已更新封面，返回书架后生效");
                }).setNegativeButton("取消",null).show();
    }

    private void range(boolean pdf) {
        EditText field=new EditText(host);
        field.setSingleLine(true);
        field.setText(String.valueOf(page+1));
        field.selectAll();
        field.setTextColor(Palette.textMain(host));
        AlertDialog dialog=AppDialogs.builder(host).setTitle(pdf ? "导出图片型 PDF" : "批量保存图片")
                .setMessage("输入 1 到 "+total+" 之间的页码，如 1,3-5。按原顺序输出，重复页仅保存一次。\n"
                        +(pdf ? "每次最多 30 页，输出不含文字层、链接和密码保护。" : "每次最多 200 页，保存为静态 JPEG。"))
                .setView(field).setPositiveButton("继续",null).setNegativeButton("取消",null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                Set<Integer> pages=PageChoices.parse(field.getText().toString(),total,
                        pdf ? PageChoices.MAX_PDF : PageChoices.MAX_IMAGES);
                dialog.dismiss();
                if (pdf) pick(pages); else confirmImages(pages);
            } catch (IllegalArgumentException bad) { field.setError("页码、顺序或数量超出范围"); }
        });
    }

    private void pick(Set<Integer> pages) {
        String title=Util.displayName(path).replaceFirst("(?i)\\.pdf$","");
        Intent save=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/pdf").putExtra(Intent.EXTRA_TITLE,title+"-选页.pdf");
        host.pendingOutput=new int[pages.size()];
        int n=0;
        for (int p:pages) host.pendingOutput[n++]=p;
        host.outputSource=path;
        try { host.startActivityForResult(save,OUTPUT); }
        catch (android.content.ActivityNotFoundException | SecurityException e) {
            host.pendingOutput=null;host.outputSource=null;host.toast("没有可用的保存位置");
        }
    }
    void confirmImages(Set<Integer> pages) {
        if (pages.isEmpty() || pages.size()>PageChoices.MAX_IMAGES) {host.toast("请选择 1 至 200 页");return;}
        List<Integer> sorted=new ArrayList<>(new TreeSet<>(pages));
        AppDialogs.builder(host).setTitle("保存 "+sorted.size()+" 页到相册？")
                .setMessage("按原页码输出静态 JPEG。动图仅导出单帧，图片可在应用外查看。")
                .setPositiveButton("保存",(d,i)->export(sorted,null)).setNegativeButton("取消",null).show();
    }

    static Bitmap render(PdfEngine engine,int index,int edge,int budget) throws IOException {
        if (index<0 || index>=engine.pageCount()) throw new IOException();
        // The system renderer estimates most page ratios until that page is opened.
        int[] size=engine.pageSize(index);
        float ratio=size!=null && size[0]>0 && size[1]>0 ? (float)size[1]/size[0] : engine.pageRatio(index);
        int[] output=PageChoices.renderSize(ratio,edge,budget);
        Bitmap image=Bitmap.createBitmap(output[0],output[1],Bitmap.Config.ARGB_8888);
        boolean rendered=false;
        try {
            image.eraseColor(Color.WHITE);
            rendered=engine.render(index,image);
            if (!rendered) throw new IOException();
            return image;
        } finally { if (!rendered) image.recycle(); }
    }
    void export(List<Integer> pages,Uri target) {
        if (path==null || !path.equals(host.path) || pages.isEmpty()
                || pages.size()>(target==null ? PageChoices.MAX_IMAGES : PageChoices.MAX_PDF)) return;
        if (host.exportJob!=null) { host.toast("请等待上一批导出结束"); return; }
        AlertDialog progress=AppDialogs.builder(host).setTitle("正在导出页面").setMessage("读取中…")
                .setNegativeButton("停止",null).show();
        Thread job=new Thread(() -> {
            int count=0;
            boolean saved=false;
            String failure="无法读取原文件，请检查权限和密码";
            PdfEngine engine=null;
            PdfDocument doc=null;
            try {
                if (target!=null && !"content".equals(target.getScheme())) throw new IOException();
                engine=PdfEngine.open(path);
                if (engine==null) throw new IOException();
                if (target!=null) doc=new PdfDocument();
                for (int index:pages) {
                    if (Thread.currentThread().isInterrupted()) return;
                    failure="无法读取第 "+(index+1)+" 页";
                    int at=count+1;
                    host.runOnUiThread(() -> { if (progress.isShowing()) progress.setMessage(at+" / "+pages.size()); });
                    Bitmap b=render(engine,index,doc==null ? 4096 : 1800,doc==null ? 6000000 : 1500000);
                    try {
                        if (Thread.currentThread().isInterrupted()) return;
                        if (doc!=null) {
                            PdfDocument.Page page=doc.startPage(new PdfDocument.PageInfo.Builder(b.getWidth(),b.getHeight(),at).create());
                            try { page.getCanvas().drawBitmap(b,null,new android.graphics.Rect(0,0,b.getWidth(),b.getHeight()),null); }
                            finally { doc.finishPage(page); }
                        } else {
                            failure="图片写入失败，请检查相册权限和可用空间";
                            ByteArrayOutputStream bytes=new ByteArrayOutputStream();
                            if (!b.compress(Bitmap.CompressFormat.JPEG,94,bytes)) throw new IOException();
                            // Keep the page number even when ImageExport truncates long book titles.
                            String name=String.format(java.util.Locale.ROOT,"%04d-%s.jpg",index+1,Util.displayName(path));
                            if (Thread.currentThread().isInterrupted()) return;
                            ImageExport.Result result=ImageExport.saveToGallery(host.getApplicationContext(),name,bytes.toByteArray());
                            if (!result.ok) { failure=result.message; return; }
                        }
                    } finally { b.recycle(); }
                    count++;
                }
                if (Thread.currentThread().isInterrupted()) return;
                failure="PDF 写入失败，请检查保存位置和可用空间";
                if (doc!=null) try (OutputStream stream=host.getContentResolver().openOutputStream(target,"w")) {
                    if (stream==null) throw new IOException();
                    doc.writeTo(stream);
                }
                saved=true;
            } catch (OutOfMemoryError exhausted) {
                failure="内存不足，请减少一次导出的页数";
            } catch (IOException | RuntimeException ignored) {
                // Report the operation that failed without exposing a private path.
            } finally {
                if (doc!=null) try { doc.close(); } catch (RuntimeException ignored) { }
                if (engine!=null) try { engine.close(); } catch (RuntimeException ignored) { }
                String cause=Thread.currentThread().isInterrupted() ? "已停止导出" : failure;
                String msg=saved ? "已导出 "+count+" 页" : cause+(target==null
                        ? "，已保存 "+count+" 页" : "，目标位置可能留有未完成的文件");
                host.runOnUiThread(() -> {
                    host.exportJob=null;
                    if (host.isFinishing() || host.isDestroyed()) return;
                    if (progress.isShowing()) progress.dismiss();
                    host.toast(msg);
                });
            }
        },"page-export");
        host.exportJob=job;
        progress.setOnDismissListener(d -> job.interrupt());
        job.start();
    }
}
