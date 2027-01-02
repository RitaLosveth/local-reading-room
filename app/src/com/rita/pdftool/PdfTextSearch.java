package com.rita.pdftool;

import android.graphics.pdf.PdfRenderer;
import android.os.Build;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** 独立只读句柄，不抢占正在渲染的 PdfView 引擎。 */
final class PdfTextSearch {
    private PdfTextSearch() { }

    static List<ReaderSearch.Hit> find(String path, String password, String query) throws Exception {
        // https://developer.android.com/reference/android/graphics/pdf/PdfRenderer.Page#searchText(java.lang.String)
        if (Build.VERSION.SDK_INT >= 35) {
            try { return Api35.find(path,password,query); }
            catch (java.io.IOException | RuntimeException unavailable) { /* Use the local engine below. */ }
        }
        List<ReaderSearch.Hit> hits=new ArrayList<>();
        String needle=query.toLowerCase(java.util.Locale.ROOT);
        if (needle.isEmpty()) return hits;
        long handle=openLocal(path,password);
        try {
            int total=RustBridge.nativePageCount(handle);
            for (int i=0; i<total && hits.size()<ReaderSearch.LIMIT && !Thread.currentThread().isInterrupted(); i++) {
                String page=RustBridge.nativePageText(handle,i);
                if (page==null || page.isEmpty()) continue;
                String lower=page.toLowerCase(java.util.Locale.ROOT);
                int matches=0;
                for (int at=lower.indexOf(needle);at>=0;at=lower.indexOf(needle,at+needle.length())) matches++;
                if (matches>0) hits.add(new ReaderSearch.Hit(i,0,"第 "+(i+1)+" 页 · "+matches+" 处匹配"));
            }
        } finally { RustBridge.nativeClose(handle); }
        return hits;
    }

    private static long openLocal(String path,String password) throws java.io.IOException {
        if (!RustBridge.available()) throw new java.io.IOException("本地文字引擎不可用");
        long handle=RustBridge.nativeOpen(path,password==null ? "" : password);
        if (handle==0) throw new java.io.IOException("无法读取 PDF 文字层");
        return handle;
    }

    static void selectPage(PdfActivity host,boolean ocr) {
        String path=host.path, password=PdfEngine.rememberedPassword(path);
        int page=host.pdfView.getCurrentPage();
        int angle=PageTools.prefs(host).getInt("angle."+Prefs.keyOf(path),0);
        String message=ocr ? "正在本机识别第 "+(page+1)+" 页，不会上传文档。" : "正在提取第 "+(page+1)+" 页文字…";
        android.app.AlertDialog busy=AppDialogs.builder(host).setMessage(message)
                .setNegativeButton("取消",null).show();
        Thread worker=new Thread(() -> {
            String text=null;
            try {
                if (ocr) {
                    text=PageOcr.recognize(host.getApplicationContext(),path,page,angle);
                } else if (Build.VERSION.SDK_INT>=35) {
                    try { text=Api35.text(path,password,page); }
                    catch (java.io.IOException | RuntimeException ignored) { }
                }
                if (!ocr && (text==null || text.trim().isEmpty())) {
                    long handle=openLocal(path,password);
                    try { text=RustBridge.nativePageText(handle,page); }
                    finally { RustBridge.nativeClose(handle); }
                }
            } catch (java.io.IOException | RuntimeException | LinkageError | OutOfMemoryError ignored) { }
            if (Thread.currentThread().isInterrupted()) return;
            String result=text;
            host.runOnUiThread(() -> {
                if (!busy.isShowing() || host.isDestroyed() || host.isFinishing()) return;
                busy.dismiss();
                if (!path.equals(host.path)) return;
                if (result==null) {
                    host.toast(ocr ? "识别失败，请检查可用空间或重新打开文件" : "无法读取本页文字层");
                    return;
                }
                if (result.trim().isEmpty()) {
                    if (ocr) host.toast("未识别到文字，请检查页面方向和清晰度");
                    else AppDialogs.builder(host).setTitle("这页没有可读的文字层")
                            .setMessage("可在本机识别本页的简体中文和英文，识别结果可能有误。")
                            .setPositiveButton("离线识别",(d,i) -> selectPage(host,true))
                            .setNegativeButton("取消",null).show();
                    return;
                }
                android.widget.ScrollView scroll=new android.widget.ScrollView(host);
                android.widget.TextView body=Ui.text(host,result,16,Palette.textMain(host));
                int pad=Ui.dp(host,18);
                body.setPadding(pad,pad/2,pad,pad);
                body.setTextIsSelectable(true);
                body.setLineSpacing(Ui.dp(host,4),1f);
                scroll.addView(body);
                AppDialogs.builder(host).setTitle("第 "+(page+1)+" 页 · "+(ocr ? "识别结果，请核对" : "长按选择文字")).setView(scroll)
                        .setNegativeButton("关闭",null).show();
            });
        },"reader-page-text");
        busy.setOnDismissListener(d -> worker.interrupt());
        worker.start();
    }

    private static final class Api35 {
        static String text(String path,String password,int page) throws java.io.IOException {
            // api-guard: 35
            try (PdfRenderer renderer=openRenderer(path,password); PdfRenderer.Page opened=renderer.openPage(page)) {
                StringBuilder result=new StringBuilder();
                for (android.graphics.pdf.content.PdfPageTextContent text:opened.getTextContents()) {
                    if (result.length()>=1024*1024) break;
                    result.append(text.getText()).append('\n');
                }
                return result.toString();
            }
        }
        static List<ReaderSearch.Hit> find(String path, String password, String query) throws Exception {
            List<ReaderSearch.Hit> hits = new ArrayList<>();
            // api-guard: 35
            try (PdfRenderer renderer = openRenderer(path, password)) {
                for (int i = 0; i < renderer.getPageCount() && hits.size() < ReaderSearch.LIMIT
                        && !Thread.currentThread().isInterrupted(); i++) {
                    try (PdfRenderer.Page page = renderer.openPage(i)) {
                        int matches = page.searchText(query).size();
                        if (matches > 0) hits.add(new ReaderSearch.Hit(i, 0, "第 " + (i + 1) + " 页 · " + matches + " 处匹配"));
                    }
                }
            }
            return hits;
        }

        private static PdfRenderer openRenderer(String path, String password) throws java.io.IOException {
            ParcelFileDescriptor fd = ParcelFileDescriptor.open(new File(path), ParcelFileDescriptor.MODE_READ_ONLY);
            try {
                // api-guard: 35. PdfRenderer 在构造成功后接管 fd。
                return new PdfRenderer(fd, new android.graphics.pdf.LoadParams.Builder().setPassword(password==null ? "" : password).build());
            } catch (java.io.IOException | RuntimeException failure) {
                try { fd.close(); } catch (java.io.IOException close) { failure.addSuppressed(close); }
                throw failure;
            }
        }
    }
}
