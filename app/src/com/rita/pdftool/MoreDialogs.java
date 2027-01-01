package com.rita.pdftool;

import android.app.AlertDialog;
import android.content.Context;

/**
 * 「更多」页的维护、清理、引擎诊断与关于弹窗协作类（从 {@link MoreView} 抽离以降低单类复杂度）。
 */
final class MoreDialogs {

    private MoreDialogs() { }

    static void confirmClearReading(Context ctx) {
        AppDialogs.builder(ctx)
                .setTitle("提示")
                .setMessage("确定清空阅读记录吗？\n\n"
                        + "会清空 PDF、漫画和小说的最近记录、阅读进度与时长，不会删除收藏、原文件或视频记录。")
                .setNegativeButton("取消", null)
                .setPositiveButton("清空", (d, w) -> {
                    Prefs.clearAllProgress();
                    ReadingStats.clearHistory(ctx, false);
                    JumpHistory.clear(ctx, false);
                    PdfEngine.clearPasswordCache();
                    ((MainActivity) ctx).toast("已清空阅读记录、进度与时长");
                    ((MainActivity) ctx).recreate();
                })
                .show();
    }

    static void confirmClearVideoHistory(Context ctx) {
        MainActivity main = (MainActivity) ctx;
        AppDialogs.builder(ctx).setTitle("清空视频观看记录？")
                .setMessage("清空视频最近记录、播放时间点和看完状态。收藏和首页固定的视频仍可打开，下次从头播放。\n\n"
                        + "原文件、视频库目录、待关联的备份和阅读记录会保留。")
                .setNegativeButton("取消", null)
                .setPositiveButton("清空", (d, w) -> {
                    boolean cleared = new VideoHistory(ctx).clearWatchHistory();
                    ReadingStats.clearHistory(ctx, true);
                    JumpHistory.clear(ctx, true);
                    if (cleared) main.videoHistoryChanged();
                    main.toast(cleared ? "已清空视频观看记录" : "没有视频观看记录可清空");
                })
                .show();
    }

    static void exportDiagnostics(Context ctx) {
        AppDialogs.builder(ctx)
                .setTitle("导出诊断信息")
                .setMessage("会生成一份文本，包含：\n"
                        + "· 版本、机型、Android 版本、屏幕参数\n"
                        + "· Rust 内核是否加载、渲染质量档位\n"
                        + "· 缓存与扫描快照的大小\n"
                        + "· 日志文件末尾 400 行\n"
                        + "· 偏好项**数量**（只数键名，不含任何路径或书名）\n\n"
                        + "⚠️ 不含阅读进度、书名、目录路径，也不含任何书籍内容。\n"
                        + "文件存在应用私有目录，不联网、不自动上传。")
                .setPositiveButton("导出", (d, w) -> {
                    MainActivity host = (MainActivity) ctx;
                    host.toast("正在导出诊断信息…");
                    new Thread(() -> {
                        java.io.File f = Diagnostics.export(host.getApplicationContext());
                        if (f != null) {
                            Debug.log("diagnostics exported -> " + f.getName());
                            Debug.flush();
                        }
                        host.runOnUiThread(() -> {
                            if (host.isFinishing() || host.isDestroyed()) return;
                            if (f == null) host.toast("导出失败（写文件出错）");
                            else host.toast("已导出：" + f.getName() + "（" + Util.size(f.length()) + "）");
                        });
                    }, "diag-export").start();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    static void confirmPruneOrphans(Context ctx) {
        AppDialogs.builder(ctx)
                .setTitle("清理已删除书的记录")
                .setMessage("只清理能确认已删除的书籍记录，包括进度、时长和单书设置。不会删除书籍文件。\n\n"
                        + "保留最近、收藏、首页固定项，以及缺少原路径、权限不足或目录无法访问的记录。")
                .setPositiveButton("清理", (d, w) -> {
                    MainActivity host = (MainActivity) ctx;
                    new Thread(() -> {
                        java.util.List<String> pinned = new java.util.ArrayList<>();
                        try {
                            for (HomeResumePins.Pin pin : new HomeResumePins(host.getApplicationContext()).entries()) {
                                if (pin.path != null && !pin.path.isEmpty()) pinned.add(pin.path);
                            }
                        } catch (Throwable ignored) { }
                        int n = Prefs.pruneOrphanDocKeys(pinned);
                        host.runOnUiThread(() -> {
                            if (host.isFinishing() || host.isDestroyed()) return;
                            host.toast(n == 0 ? "没有可清理的记录" : "已清理 " + n + " 条记录");
                            host.recreate();
                        });
                    }, "prune-orphans").start();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    static String engineLabel() {
        if (RustBridge.available()) {
            try {
                String v = RustBridge.nativeVersion();
                if (RustBridge.nativeAdd(2, 3) == 5 && v != null && !v.isEmpty()) {
                    return "Rust 内核";
                }
                return "Rust 内核（自检异常）";
            } catch (Throwable t) {
                return "Rust 内核（调用失败）";
            }
        }
        return "系统 PdfRenderer";
    }

    static void showEngineDetail(Context ctx) {
        final String summary;
        if (RustBridge.available()) {
            String v;
            try {
                v = RustBridge.nativeVersion();
            } catch (Throwable t) {
                v = "调用失败";
            }
            summary = "当前内核：Rust（hayro）\n版本：" + v;
        } else {
            StringBuilder sb = new StringBuilder();
            sb.append("当前内核：系统 PdfRenderer\n");
            sb.append("Rust 内核未启用");
            String why = RustBridge.unavailableReason();
            if (why != null && !why.isEmpty()) sb.append("\n原因：").append(why);
            summary = sb.toString();
        }

        AlertDialog.Builder b = AppDialogs.builder(ctx)
                .setTitle("阅读引擎")
                .setMessage(summary)
                .setPositiveButton("知道了", null);
        if (RustBridge.available()) {
            b.setNeutralButton("自检", (d, w) -> showEngineSelfTest(ctx));
        }
        b.show();
    }

    static void showEngineSelfTest(Context ctx) {
        StringBuilder sb = new StringBuilder();
        try {
            RustBridge.nativeVersion();
        } catch (Throwable ignored) { }
        int chk = -1;
        try {
            chk = RustBridge.nativeAdd(2, 3);
        } catch (Throwable ignored) { }
        int panicChk = -1;
        boolean survived = false;
        try {
            panicChk = RustBridge.nativeSelfTestPanic();
            survived = true;
        } catch (Throwable ignored) { }

        sb.append("链路自检：2+3=").append(chk)
                .append(chk == 5 ? " ✓" : " ✗").append("\n")
                .append("panic 拦截：")
                .append(!survived ? "取不到（异常）"
                        : panicChk == 1 ? "✓ 已拦下" : "✗ 未拦下").append("\n")
                .append("设备 ABI：").append(NativeProbe.abiInfo());

        AppDialogs.builder(ctx)
                .setTitle("引擎自检")
                .setMessage(sb.toString())
                .setPositiveButton("知道了", null)
                .show();
    }

    static void showAbout(Context ctx) {
        String engine;
        if (RustBridge.available()) {
            String v;
            try {
                v = RustBridge.nativeVersion();
            } catch (Throwable t) {
                v = "调用失败: " + t;
            }
            engine = "Rust 内核（" + v + "）";
        } else {
            engine = "Android 系统自带的 PdfRenderer";
        }
        AppDialogs.builder(ctx)
                .setTitle("关于软件")
                .setMessage(ctx.getString(R.string.app_name) + " " + BuildConfig.VERSION_NAME
                        + "\n\n离线阅读 PDF、漫画和小说，也可播放本地视频。"
                        + "\n• PDF：支持缩放、目录跳转和自动裁边。"
                        + "\n• 漫画：支持 CBZ、ZIP、7Z、RAR 和图片文件夹。"
                        + "\n• 小说：支持 TXT 和 EPUB，可上下滚动或左右翻页。"
                        + "\n• 视频：支持浏览文件夹、收藏和续播，使用 LibVLC 播放多种本地格式。"
                        + "\n\n备份包含阅读和观看进度、最近记录、收藏及视频屏蔽名单。原文件需另行复制。"
                        + "\n\n阅读文件和记录保存在本机。应用通过 GitHub 检查和下载更新。"
                        + "\n\nPDF 阅读内核\n" + engine)
                .setPositiveButton("知道了", null)
                .show();
    }
}
