package com.rita.pdftool;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.List;

/**
 * 小说阅读页。
 *
 * <p>外壳结构照 {@link PdfActivity}：顶部一条（返回 / 标题 / 目录 / 菜单）、
 * 正文区域、底部一条（上一页 / 页码 / 下一页 + 工具行），
 * 上下栏用 {@link GlassPanel}（不透明实色 + 发丝描边）。
 *
 * <p>差别只在正文：{@code PdfActivity} 里是渲染位图的 {@link PdfView}，
 * 这里是自绘文字的 {@link NovelTextView}。
 *
 * <p>进度复用既有体系：{@link Prefs#setProgress} 存「第几屏 / 总屏数 / 屏内比例」，
 * 「已读」用 {@link Prefs#markRead}，阅读时长用 {@link Prefs#addReadSeconds}，
 * 打开时间用 {@link Prefs#setOpenTime}——一个键都没新造。
 */
public class NovelActivity extends BaseActivity implements NovelTextView.Listener {

    public static final String EXTRA_PATH = "path";

    private static final String STATE_PATH = "novel_path";
    private static final String STATE_CHAPTER = "novel_chapter";
    private static final String STATE_PAGE = "novel_page";
    private static final String STATE_RATIO = "novel_ratio";

    private final Handler ui = new Handler(Looper.getMainLooper());

    private NovelTextView view;
    private LinearLayout topBar;
    private PageMotion.Progress overallProgress;
    private LinearLayout bottomBar;
    private TextView title;
    private TextView chapterLabel, cornerProgress;
    private int cornerPercent = -1;
    private TextView pageInfo;
    private SeekBar progress;
    /** 亮度遮罩（1.24.0），只压正文，不压工具栏 */
    private View dimView;
    /** 自动滚动按钮（文字在「自动」/「调速」之间切；暂停在弹窗里） */
    private TextView autoBtn;

    private String path;
    private NovelSource source;
    private NovelStudy study;
    private NovelTxtSupport txtSupport;
    private NovelBackground background;
    private static final int PICK_PAPER = 1102;
    private final Runnable paceTick = new Runnable() {
        @Override public void run() {
            if (!readerResumed) return;
            study.sample(loaded && hasWindowFocus() && !draggingProgress && !autoRunning
                    && stylePanel == null && !NovelSpeechService.active(path));
            ui.postDelayed(this, 5000);
        }
    };
    /**
     * 外部打开时的书名：拿得到原文件名就用它覆盖 {@link NovelSource#bookTitle()}。
     *
     * <p>为什么需要（1.24.0）：{@code content://} 只能拷成缓存副本，
     * 副本名是 {@code doc_<16 位哈希>.txt}——那是给缓存当键用的，
     * 直接当书名显示就是一串乱码似的十六进制。真机截图里标题栏就是这么写的。
     * 文件管理器 / 相册类应用都会报 {@code OpenableColumns.DISPLAY_NAME}，
     * 取到就用它；取不到才退回副本名（总比空白强）。
     */
    private String titleOverride = null;
    private boolean loaded = false;
    private boolean readToEnd;
    private AlertDialog volumeDialog;
    private Thread volumeLookup;
    private ReaderFavorite favorite;
    private ReaderChromeLock chromeLock;
    private boolean barVisible = true;
    private boolean suppressProgressCallback = false;
    private boolean draggingProgress;
    private int safeLeft, safeRight, safeBottom;

    // ---- 自动阅读（复用 AutoScroller 的时间轴，不另写定时器） ----
    private AutoScroller autoScroller;
    private float autoTravel;
    private boolean autoRunning = false;
    private int sleepMinutes;
    private final Runnable sleepStop = () -> {
        stopAuto();
        savePosition();
        toast("定时结束，已停止自动阅读");
    };
    /** 自动滚动档位（dp/s），乘屏幕 density 后交给时间轴。 */
    private static final float[] AUTO_DP_PER_SEC = {30f, 60f, 100f, 150f};
    private static final int[] AUTO_PAGE_INTERVAL_MS = {22000, 10000, 6000, 4000};
    private static final String[] AUTO_SPEED_LABELS = {"慢速", "标准", "快速", "很快"};

    /** 阅读时长统计：进入前台的时间点 */
    private long resumeAt = 0;
    private boolean readerResumed;

    /**
     * 我们自己拷进缓存的副本路径（外部 Uri 打开时才有），退出时删。
     *
     * <p>⚠️ 与 {@code PdfActivity.tempCopy} 同一套语义：只删「本页自己造的那一份」，
     * 绝不碰用户真实文件。为空表示这次不是从 Uri 打开的，什么都不用删。
     *
     * <p>删掉不会丢进度：进度键是路径的 SHA-256（{@link Prefs#keyOf}），
     * 而副本名按 Uri 哈希稳定，下次打开同一个文件命中的还是同一个键。
     */
    private String tempCopy = null;

    @Override
    protected void createContent(Bundle b) {
        sessionMode = new ReadingSession(this, b);
        setContentView(R.layout.activity_novel);
        AppDialogs.styleReaderLoading(findViewById(R.id.loading_panel));

        view = findViewById(R.id.novel_view);
        topBar = findViewById(R.id.top_bar);
        bottomBar = findViewById(R.id.bottom_bar);
        title = findViewById(R.id.title);
        chapterLabel = findViewById(R.id.chapter_label);
        cornerProgress = findViewById(R.id.novel_corner_progress);
        cornerProgress.setTextColor(0xfff2efdf);
        cornerProgress.setBackground(Ui.rect(0xb922291f, dp(14)));
        pageInfo = findViewById(R.id.page_info);
        progress = findViewById(R.id.progress_bar);
        dimView = findViewById(R.id.dim_view);
        autoBtn = findViewById(R.id.btn_auto);

        study = new NovelStudy(this, view);
        background = new NovelBackground(this, view);
        view.setListener(this);
        setupBars();
        applyReaderChrome();
        overallProgress = ReaderTopBar.addProgress(findViewById(R.id.novel_root), statusBarHeight());
        chromeLock = new ReaderChromeLock(findViewById(R.id.novel_root), b, cornerTextHeight(),
                () -> setBarsVisible(!chromeLock.isLocked()));
        if (chromeLock.isLocked()) setBarsVisible(false);
        setupIntro();

        String saved = (b != null) ? b.getString(STATE_PATH) : null;
        // 旧版状态也可能带已被清理的缓存副本。重新解析 URI，复用或重建缓存并恢复原书名。
        if (saved != null && getIntent().getData() != null && Prefs.isTransientPath(saved)) {
            openFromUri(getIntent().getData());
            return;
        }
        path = saved != null ? saved : Util.canonicalPath(getIntent().getStringExtra(EXTRA_PATH));

        // 🔴 外部打开（1.24.0 修）：manifest 给本页声明了 VIEW + text/plain +
        // application/epub+zip，但原来只读 EXTRA_PATH —— 从文件管理器点开一本
        // txt/epub，Intent 里带的是 **Uri**，EXTRA_PATH 为 null，于是直接
        // 「没有指定文件」→ finish()。表现为「点了闪一下就退回桌面」。
        // 现在按 PdfActivity 的顺序来：先认 bundle（进程回收重建），再认
        // EXTRA_PATH（App 内打开），最后认 Uri（外部打开）。
        //
        // ⚠️ 这里**必须再用一次 getIntent().getData()**，而不是只在 b == null 时取：
        // 「b 存在但 STATE_PATH 也空」是可能发生的——Activity 被系统回收时若
        // 还没进到 bindBook，onSaveInstanceState 存下的 path 就是 null。
        if (path == null || path.isEmpty()) {
            Uri u = getIntent().getData();
            // 键盘/字体变化不会重建，但旋转重建时 b != null 且 Uri 还在：
            // 这时仍走 Uri 是对的，因为 STATE_PATH 为空说明上次压根没打开成功。
            if (u != null) {
                openFromUri(u);
                return;
            }
        }

        if (path == null || path.isEmpty()) {
            toast("没有指定文件");
            finish();
            return;
        }
        if (saved != null && b.containsKey(STATE_CHAPTER)) {
            // 进程被回收后重建：直接回到上次的章与屏
            openBook(path, b.getInt(STATE_CHAPTER, 0), b.getInt(STATE_PAGE, 0),
                    b.getFloat(STATE_RATIO, 0f));
        } else {
            openBook(path, -1, -1, 0f);
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        if (!hasContent()) { super.onSaveInstanceState(out); return; }
        sessionMode.save(out);
        super.onSaveInstanceState(out);
        chromeLock.save(out);
        // ⚠️ 必须有：PdfActivity 当年漏了这一步，进程被回收后回来会跳回第一本
        // （CHANGELOG「已知未修」第一条）。小说页从一开始就补上。
        // 临时副本由原 URI 恢复。未绑定或未排版时保留文件身份，从持久进度续读，
        // 避免把控件初始的第 0 章第 0 屏覆盖到真实进度上。
        if (tempCopy != null && getIntent().getData() != null) return;
        out.putString(STATE_PATH, path);
        if (loaded && view != null && view.pageCount() > 0 && stylePanel == null) {
            out.putInt(STATE_CHAPTER, view.chapter());
            out.putInt(STATE_PAGE, view.page());
            out.putFloat(STATE_RATIO, view.currentRatio());
        }
    }

    // ============================================================
    //  装配
    // ============================================================

    private void setupBars() {
        topBar.setVisibility(View.VISIBLE);
        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        favorite = new ReaderFavorite(this);
        ReaderBottomBar.click(findViewById(R.id.btn_menu), v -> runReadingAction(this::showMenu));
        ReaderBottomBar.click(findViewById(R.id.btn_prev), v -> prevPage());
        ReaderBottomBar.click(findViewById(R.id.btn_next), v -> nextPage());
        ReaderBottomBar.click(findViewById(R.id.btn_first), v -> { manualMove(); study.reset(); view.gotoPage(0); });
        ReaderBottomBar.click(findViewById(R.id.btn_last), v -> { manualMove(); study.reset(); view.goToChapterEnd(); });

        ReaderBottomBar.bind(bottomBar, () -> runReadingAction(this::showLocation), () -> runReadingAction(this::pickReadingMode),
                () -> pickStyle(R.id.btn_dim), () -> pickStyle(R.id.btn_presentation), () -> runReadingAction(this::showAutoControls),
                () -> chromeLock.lock(), true);
        Anim.bindPress(findViewById(R.id.btn_back));
        Anim.bindPress(findViewById(R.id.btn_menu));

        progress.setMax(ReaderProgress.NOVEL_TICKS);
        progress.setKeyProgressIncrement(ReaderProgress.NOVEL_TICKS / 1000);
        progress.setOnTouchListener(new View.OnTouchListener() {
            float originY, previousX;
            double tick;
            private void move(float x, float y) {
                int width = Math.max(1, progress.getWidth() - progress.getPaddingLeft() - progress.getPaddingRight());
                boolean fine = y < originY - Ui.dp(NovelActivity.this, 40);
                if (fine) {
                    double span = Math.min(1d, 10d / Math.max(1, view.chapterCount()));
                    tick += (x - previousX) * span * progress.getMax() / width;
                } else tick = (x - progress.getPaddingLeft()) * (double) progress.getMax() / width;
                previousX = x;
                tick = Math.max(0, Math.min(progress.getMax(), tick));
                int value = (int) Math.round(tick);
                progress.setProgress(value);
                previewChapter(value, fine);
            }
            @Override public boolean onTouch(View bar, MotionEvent event) {
                if (!loaded || source == null || view.chapterCount() <= 0) return false;
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        originY = event.getY();
                        draggingProgress = true;
                        view.stopMotion();
                        stopAuto();
                        ui.removeCallbacks(hideBars);
                        bar.getParent().requestDisallowInterceptTouchEvent(true);
                        bar.setPressed(true);
                        move(event.getX(), event.getY());
                        break;
                    case MotionEvent.ACTION_MOVE:
                        if (draggingProgress) move(event.getX(), event.getY());
                        break;
                    case MotionEvent.ACTION_CANCEL:
                    case MotionEvent.ACTION_UP:
                        boolean commit = draggingProgress && event.getActionMasked() == MotionEvent.ACTION_UP;
                        if (commit) move(event.getX(), event.getY());
                        draggingProgress = false;
                        bar.setPressed(false);
                        bar.getParent().requestDisallowInterceptTouchEvent(false);
                        if (commit) seekBook(progress.getProgress()); else updateChrome();
                        scheduleBarHide();
                        break;
                }
                return true;
            }
        });
        progress.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int value, boolean fromUser) {
                if (!fromUser || suppressProgressCallback) return;
                if (!loaded || view.chapterCount() <= 0) return;
                if (draggingProgress) previewChapter(value, false);
                else seekBook(value);
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {
                draggingProgress = true;
                view.stopMotion();
                ui.removeCallbacks(hideBars);
                stopAuto();
            }
            @Override public void onStopTrackingTouch(SeekBar sb) {
                int target = sb.getProgress();
                draggingProgress = false;
                seekBook(target);
                scheduleBarHide();
            }
        });
    }

    private void previewChapter(int value, boolean fine) {
        int count = view.chapterCount();
        int chapter = ReaderProgress.novelChapter(value, count);
        String label = source.title(chapter);
        ReaderTopBar.setLocation(chapterLabel, (fine ? "精调 · " : "上滑精调 · ")
                + (label == null || label.isEmpty() ? "第 " + (chapter + 1) + " 章" : label));
        pageInfo.setText("第 " + (chapter + 1) + " / " + count + " 章");
        ReaderBottomBar.updateProgressLabels(bottomBar, (fine ? "精调 " : "进度 ") + (chapter + 1) + " / " + count,
                (int) (100L * value / ReaderProgress.NOVEL_TICKS));
    }

    private void seekBook(int value) {
        study.reset();
        if (!loaded || source == null || view.chapterCount() <= 0) return;
        manualMove();
        rememberChapter();
        int count = view.chapterCount();
        int chapter = ReaderProgress.novelChapter(value, count);
        readToEnd = false;
        if (view.chapter() != chapter) view.setChapter(source, chapter);
        if (value == progress.getMax()) {
            view.goToChapterEnd();
            confirmBookFinished();
        } else {
            view.seekChapterFraction(ReaderProgress.novelFraction(value, count));
        }
        updateChrome();
        savePosition();
    }

    /** 首屏介绍 + 接着读的提示 */
    private void setupIntro() {
        // 读取统一的阅读工具栏自动收起设置，点中间召回。
        scheduleBarHide();
    }

    /** Keep reading controls and the document viewport clear of the system bars. */
    private void applyReaderChrome() {
        if (Build.VERSION.SDK_INT >= 30) {   // api-guard: 30
            getWindow().setDecorFitsSystemWindows(false);
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        }
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        updateStatusBarInk();

        ReaderTopBar.applyHeight(topBar, title, chapterLabel, statusBarHeight());
        applyCornerInsets();
        updateReadingInsets();
        bottomBar.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            if (b - t != oldB - oldT) updateReadingInsets();
        });

        ReaderBottomBar.applyInsets(bottomBar);
        ReaderTopBar.applySurface(topBar);
        ReaderTopBar.applySurface(bottomBar);
    }

    private int cornerTextHeight() {
        android.graphics.Paint.FontMetricsInt fm = cornerProgress.getPaint().getFontMetricsInt();
        return fm.bottom - fm.top + cornerProgress.getPaddingTop() + cornerProgress.getPaddingBottom();
    }

    private void applyCornerInsets() {
        View root = findViewById(R.id.novel_root);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            safeLeft = insets.getSystemWindowInsetLeft();
            safeRight = insets.getSystemWindowInsetRight();
            safeBottom = insets.getSystemWindowInsetBottom();
            if (Build.VERSION.SDK_INT >= 30) {   // api-guard: 30
                android.graphics.Insets safe = insets.getInsets(android.view.WindowInsets.Type.navigationBars()
                        | android.view.WindowInsets.Type.displayCutout());
                safeLeft = safe.left;
                safeRight = safe.right;
                safeBottom = safe.bottom;
            }
            updateReadingInsets();
            return insets;
        });
        root.requestApplyInsets();
    }

    private void updateReadingInsets() {
        int dock = barVisible ? Math.max(safeBottom, bottomBar.getHeight()) : safeBottom;
        int bodyTop = dp(14) + (barVisible ? topBar.getLayoutParams().height : 0);
        int bodyBottom = dock + Math.max(dp(26), cornerTextHeight() + dp(12));
        if (view.getHeight() > 0) bodyBottom = Math.min(bodyBottom, Math.max(0, view.getHeight() - bodyTop - dp(48)));
        int left = safeLeft + dp(26), right = safeRight + dp(26);
        FrameLayout.LayoutParams chip = (FrameLayout.LayoutParams) cornerProgress.getLayoutParams();
        int end = dp(16) + (view.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL ? safeLeft : safeRight);
        int chipBottom = dock + dp(barVisible ? 12 : 5);
        if (chip.bottomMargin != chipBottom || chip.getMarginEnd() != end) {
            chip.bottomMargin = chipBottom;
            chip.setMarginEnd(end);
            cornerProgress.setLayoutParams(chip);
        }
        if (view.getPaddingLeft() != left || view.getPaddingTop() != bodyTop
                || view.getPaddingRight() != right || view.getPaddingBottom() != bodyBottom) {
            NovelTextView.PreviewPosition anchor = view.previewPosition();
            view.setPadding(left, bodyTop, right, bodyBottom);
            view.previewStyle(anchor);
        }
    }

    /** 状态栏高度；取不到主题属性时按 24dp 兜底（与阅读器一致） */
    private int statusBarHeight() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        if (id > 0) {
            int h = getResources().getDimensionPixelSize(id);
            if (h > 0) return h;
        }
        return dp(24);
    }

    // ============================================================
    //  打开
    // ============================================================

    private int openGeneration;

    private void openBook(String p, int startChapter, int startPage, float ratio) {
        openBook(p, startChapter, startPage, ratio, Prefs.txtEncoding(p), false);
    }

    private void openBook(String p, int startChapter, int startPage, float ratio,
                          TxtNovelSource.Encoding encoding, boolean changed) {
        int generation = ++openGeneration;
        spokenChapter = -1;
        NovelSpeechService.stopReading();
        study.reset();
        if (txtSupport != null) txtSupport.cancel();
        NovelTxtSupport nextSupport = new NovelTxtSupport(this, p, sessionMode.temporary);
        volumeLookup = null;
        boolean switching = loaded && source != null && !p.equals(path);
        boolean keep = loaded && source != null;
        if (keep) {
            savePosition();
            saveReadTime();
        }
        loaded = false;
        favorite.bind(null, Prefs.FAV_SCOPE_NOVEL);
        showLoading(true, "正在打开…");
        final String target = p;
        new Thread(() -> {
            NovelSource s = null;
            String err = null;
            try {
                NovelChapterRules.Compiled rules = NovelChapterRules.compile(Prefs.getNovelTxtChapterRules());
                s = nextSupport.load(new File(target), encoding, rules);
            } catch (Throwable t) {
                err = String.valueOf(t.getMessage());
            }
            final NovelSource fs = s;
            final String fe = err;
            ui.post(() -> {
                if (generation != openGeneration || isFinishing() || isDestroyed()) {
                    if (fs != null) fs.close();
                    return;
                }
                showLoading(false, null);
                if (fs == null) {
                    String message = fe == null || "null".equals(fe) ? "无法打开这个文件" : fe;
                    if (keep) {
                        loaded = true;
                        if (readerResumed) resumeAt = System.currentTimeMillis();
                        favorite.bind(path, Prefs.FAV_SCOPE_NOVEL);
                        if (switching) {
                            toast("无法打开 " + new File(target).getName());
                            return;
                        }
                        if (!changed) { toast("未能刷新，已保留原文：" + message); return; }
                        AppDialogs.builder(this).setTitle("未更改编码").setMessage(message)
                                .setPositiveButton("重选", (d, w) -> chooseEncoding())
                                .setNegativeButton("关闭", null).show();
                    } else showError(message);
                    return;
                }
                if (switching) {
                    path = target;
                    titleOverride = null;
                }
                if (changed) Prefs.setTxtEncoding(target, encoding);
                txtSupport = nextSupport;
                bindBook(fs, target, startChapter, startPage, ratio);
                if (fs instanceof TxtNovelSource)
                    txtSupport.opened(this, (TxtNovelSource) fs, encoding);
            });
        }, "novel-load").start();
    }

    /**
     * 从外部 Uri 打开（文件管理器 / 其他应用点开的 txt、epub）。
     *
     * <p>可读的本地原件直接打开，书架和接卷共用原件路径。需要复制时在后台执行。
     * 原来是主线程直接读整个文件——
     * 一本几 MB 的 txt 在 onCreate 里同步读完，主线程被钉住，系统会弹 ANR。
     * 拷完再回主线程真正打开（{@link PdfActivity#openFromUri} 同一套做法）。
     *
     * <p>副本命名保住原后缀（见 {@link Util#copyToCache(Context, Uri, String)}）：
     * {@code .txt} 没有魔数，{@link NovelSource#open} 只能靠后缀认格式，
     * 一律叫 {@code .pdf} 就打不开了。
     *
     * <p>后缀从哪来：优先 MIME，其次 Uri 自身路径的后缀。两个都拿不到时
     * 兜底 {@code .txt}——小说页能走到这里，本来就只有 txt / epub 两类 Intent。
     */
    private void openFromUri(final Uri uri) {
        toast("正在打开…");
        showLoading(true, "正在打开…");
        final int generation = ++openGeneration;
        final String inbound = getIntent().getType();
        path = null;
        loaded = false;
        new Thread(() -> {
            String externalPath = LocalDocuments.path(uri, false);
            File original = externalPath == null ? null : new File(externalPath);
            boolean useOriginal = original != null && original.isFile() && original.canRead()
                    && ("file".equals(uri.getScheme()) || Util.isNovelName(original.getName()));
            String local = useOriginal ? externalPath : Util.copyToCache(this, uri, guessNovelExt(uri, inbound));
            String originalName = useOriginal ? null : queryDisplayName(uri);
            runOnUiThread(() -> {
                if (generation != openGeneration || isFinishing() || isDestroyed()) {
                    // When a newer request is active it may share the same cached URI. Cold-start cleanup handles orphans.
                    if (!useOriginal && local != null && generation == openGeneration && isFinishing())
                        Util.deleteQuietly(local);
                    return;
                }
                showLoading(false, null);
                if (local == null) {
                    toast("读取文件失败");
                    finish();
                    return;
                }
                titleOverride = originalName;
                if (!useOriginal) tempCopy = local;
                // ⚠️ 这一份由本页负责删（onDestroy），与 PdfActivity 一致：
                // 「谁造的垃圾谁清」。代价是同一个文件再打开一次要重新拷一遍，
                // 但小说本体是几 MB 的文本，拷一次是毫秒级，换「缓存不无限长」值得。
                // 「进程被杀没来得及删」的残留由冷启动 Util.purgeStaleCacheCopies 兜。
                // 删掉不会丢进度：进度键是路径的 SHA-256，而副本名按 Uri 哈希稳定，
                // 下次打开同一个文件命中的还是同一个键。
                // 统一成扫描用的写法：进度键是路径的 SHA-256，
                // 同一本书换个路径写法就会写出第二套记录。
                String canonical = Util.canonicalPath(local);
                path = canonical;
                openBook(canonical, -1, -1, 0f);
            });
        }, "novel-copy").start();
    }

    /**
     * 标题栏 / 文件信息里该显示的书名。
     *
     * <p>规则只有一条：**容器自己报的标题能用就用它**，只有当它是缓存副本名时
     * 才换成外部查到的原名（1.24.0）。
     *
     * <p>为什么不能无条件优先 {@code titleOverride}：{@code content://} 打开的 epub
     * 里，{@link EpubNovelSource#bookTitle()} 读的是 OPF 的 {@code <title>}——
     * 那才是作者写的真书名（常常是中文全名），而 DISPLAY_NAME 只是磁盘上的文件名
     * （可能是 `book_v2_final.epub`）。无条件覆盖等于把更好的信息丢掉。
     * 反过来，txt 走拷贝路时 {@code bookTitle()} 就是「副本名去后缀」= `doc_<hash>`，
     * 那种情况才必须换成原名。
     */
    private String displayTitle() {
        if (source == null) return titleOverride != null ? titleOverride : "";
        String own = source.bookTitle();
        if (own != null && !own.isEmpty() && !Util.isCacheCopyName(own + "." + source.kind())) {
            return own;
        }
        return titleOverride != null ? titleOverride : own;
    }

    /**（{@link android.provider.OpenableColumns#DISPLAY_NAME}）。
     *
     * <p>为什么需要（1.24.0）：这条路上文件被拷成 {@code doc_<16 位哈希>.txt}，
     * 而 {@link TxtNovelSource#bookTitle()} 取的是「文件名去掉扩展名」——
     * 于是标题栏显示一串哈希、文件信息里也写着哈希，主人一眼看不出这是哪本书
     * （真机截图实证）。书名只有一个可靠来源，就是原应用报的 DISPLAY_NAME。
     *
     * <p>拿不到就返回 null，退回副本名。绝不为了好看去猜。
     */
    private String queryDisplayName(Uri uri) {
        try (android.database.Cursor c = getContentResolver().query(uri,
                new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (n != null && !n.trim().isEmpty()) return stripNovelSuffix(n.trim());
            }
        } catch (Throwable ignored) { }
        // 查不到就退回 Uri 最后一段，总比哈希可读
        try {
            String p = uri.getPath();
            if (p != null) {
                int i = p.lastIndexOf('/');
                String n = i >= 0 ? p.substring(i + 1) : p;
                if (!n.isEmpty()) return stripNovelSuffix(n);
            }
        } catch (Throwable ignored) { }
        return null;
    }

    /**
     * 去掉书名里的 {@code .txt} / {@code .epub} 后缀。
     *
     * <p>标题栏要的是书名，不是文件名——{@link TxtNovelSource#bookTitle()}
     * 也是这么处理的（文件名去后缀），两边口径必须一致，
     * 否则同一个文件从书架进和从文件管理器进，标题栏会差一个后缀。
     */
    private static String stripNovelSuffix(String name) {
        String lower = name.toLowerCase(java.util.Locale.US);
        if (lower.endsWith(".txt")) return name.substring(0, name.length() - 4);
        if (lower.endsWith(".epub")) return name.substring(0, name.length() - 5);
        return name;
    }

    /**
     * 猜这份外部内容的扩展名（只可能返回 {@code .txt} / {@code .epub}）。
     *
     * <p>先看 MIME：{@code application/epub+zip} 是最可靠的信号。
     * 再看 Uri 路径后缀——部分文件管理器给 txt 报 {@code application/octet-stream}
     * 或干脆不报 MIME，但路径里的 {@code .txt} / {@code .epub} 通常还在。
     */
    private String guessNovelExt(Uri uri, String inbound) {
        if ("application/epub+zip".equals(inbound)) return ".epub";
        String name = LocalDocuments.displayName(this, uri);
        if (name != null && name.toLowerCase(java.util.Locale.ROOT).endsWith(".epub")) return ".epub";
        try {
            String mime = getContentResolver().getType(uri);
            if (mime != null) {
                String m = mime.toLowerCase(java.util.Locale.US);
                if (m.contains("epub")) return ".epub";
                if (m.startsWith("text/")) return ".txt";
            }
        } catch (Throwable ignored) { }
        String p = uri.getPath();
        if (p != null) {
            String lower = p.toLowerCase(java.util.Locale.US);
            if (lower.endsWith(".epub")) return ".epub";
            if (lower.endsWith(".txt")) return ".txt";
        }
        return ".txt";
    }

    private void bindBook(NovelSource s, String target, int startChapter, int startPage,
                          float ratio) {
        if (source != null && source != s) {
            try { source.close(); } catch (Throwable ignored) { }
        }
        loaded = false;
        if (s instanceof TxtNovelSource) {
            ((TxtNovelSource) s).setCleaner(NovelTextCleaner.compile(Prefs.getNovelTxtCleaner()));
        }
        source = s;
        applyBrightness();
        appliedResumeStyle = Prefs.effectiveNovelStyle(target);
        view.applyTextStyle(appliedResumeStyle);
        updateStatusBarInk();
        folder = new ReaderFolder(this, target, Prefs.SCOPE_NOVEL);
        view.setHorizontal(!folder.vertical(!Prefs.isNovelHorizontal()));
        // 书名优先级见 displayTitle()：只在书名是缓存哈希时才用外部查到的原名
        jumps.dismiss();
        title.setText(sessionMode.label(displayTitle()));

        // 章号三个来源，优先级从高到低：Bundle（进程被回收后重建）→ Prefs（普通重开）
        // → 0（第一次读）。⚠️ 少了中间那一层就会出现「epub 读到第二章，
        // 杀进程重开却永远回到第一章」——Bundle 只在那一种场景下存在。
        Prefs.NovelPosition saved = Prefs.getNovelPosition(target);
        s.useOriginalOrder(saved != null && saved.orderMode == ChapterOrder.ORIGINAL);
        int ch = startChapter >= 0 ? startChapter : saved == null ? 0 : saved.chapter;
        if (startChapter < 0 && saved != null && saved.orderMode == ChapterOrder.LEGACY && !saved.finished) {
            // Earlier releases persisted the position in file order. Migrate only once.
            ch = s.legacyIndex(ch, saved.chapters);
        }
        if (s instanceof TxtNovelSource && startChapter < 0)
            ch = txtSupport.restore((TxtNovelSource) s, saved, ch);
        ch = Math.max(0, Math.min(ch, Math.max(0, s.chapterCount() - 1)));
        view.setChapter(s, ch);
        readToEnd = !(s instanceof TxtNovelSource && ((TxtNovelSource) s).appended)
                && saved != null && saved.finished && saved.chapters == s.chapterCount()
                && saved.chapter == ch;
        restoreProgress(target, startPage, ratio, saved, startChapter < 0);
        // ⚠️ loaded 必须在「恢复到上次进度之后」才置 true。
        // 否则 setChapter → relayout → onPageChanged(0, total) 会先跑一遍
        // savePosition()，把「第 1 屏」盖掉 Prefs 里的旧进度，
        // 紧接着 restoreProgress 读到的是刚被自己写坏的值 —— 表现为
        // 「上次读到第 3 屏，重开却永远回到第 1 屏」。
        // savePosition / updateChrome 都以 loaded 为闸，这里顺序就是那道闸。
        loaded = true;
        if (readerResumed) resumeAt = System.currentTimeMillis();
        favorite.bind(target, Prefs.FAV_SCOPE_NOVEL);
        savePosition();
        study.bind(source, sessionMode.temporary);
        if (!sessionMode.temporary) recordOpened(target);
        updateChrome();
    }

    private void recordOpened(String target) {
        Prefs.markRead(target);
        // 列表、系统选书和外部打开都只在成功加载后写入「最近」。
        NovelView.pushRecent(target);
        Prefs.setOpenTime(target, System.currentTimeMillis());
    }

    /**
     * 恢复进度。
     *
     * <h3>进度语义：章内屏号，不是整本屏号</h3>
     * 存的 {@code page} 是<b>当前章内的屏号</b>，{@code total} 是当前章的总屏数，
     * {@code ratio} 是屏内比例。新版另外保存字符锚点与全书完成状态。
     *
     * <h3>⚠️ 已知取舍：换字号后跨章定位不精确</h3>
     * 章节号本身是可靠的（由调用方传进来，或从 Bundle 恢复）；章内屏号在重排后
     * 会偏——因为屏的划分变了。要精确对齐得把<b>全书</b>一次性排版出各章屏数，
     * 几 MB 的中文小说要几十秒，不可接受。
     * 所以现状是：<b>章对、章内近似</b>；同一章内靠 {@code ratio} 换算字符偏移，
     * 停在同一段落的概率很高（{@link NovelTextView#restore}）。
     * 这条写在这里而不是藏着，是因为它确实是限制，不是「应该没问题」。
     */
    private void restoreProgress(String target, int savedPage, float ratio,
                                 Prefs.NovelPosition pos, boolean resume) {
        Prefs.Progress pr = Prefs.getProgress(target);
        int page;
        float r;
        if (pos != null && (resume || pos.chapter == view.chapter()) && pos.character >= 0) {
            if (readToEnd) view.goToChapterEnd();
            else view.seekToPosition(pos.character, pos.illustration);
            return;
        }
        if (savedPage >= 0) {
            page = savedPage;
            r = ratio;
        } else {
            if (pr == null || (pos != null && pos.chapter != view.chapter())) return;
            page = pr.page;
            r = pr.ratio;
        }
        view.restore(page, r);
        updateChrome();
    }

    private void showError(String msg) {
        android.app.AlertDialog.Builder dialog = AppDialogs.builder(this)
                .setTitle("打不开").setMessage(msg).setPositiveButton("返回", (d, w) -> finish())
                // 只在取消时退出；“更换编码”关闭此弹窗后还要继续重试。
                // https://developer.android.com/reference/android/content/DialogInterface.OnCancelListener
                .setOnCancelListener(d -> finish());
        if (NovelSource.isTxt(path)) dialog.setNeutralButton("更换编码", (d, w) -> chooseEncoding());
        dialog.show();
    }

    // ============================================================
    //  进度与时长
    // ============================================================

    /** 存进度：章内屏号进 pg2_，章号单独进 nch_ */
    private void savePosition() {
        if (sessionMode.temporary) return;
        if (!loaded || source == null || path == null || stylePanel != null) return;
        int total = view.pageCount();
        if (total <= 0) return;
        boolean atEnd = view.isAtEnd();
        if (!atEnd) readToEnd = false;
        boolean finished = readToEnd && atEnd;
        int count = view.chapterCount();
        int saveChapter = finished && count > 0 ? count - 1 : view.chapter();
        boolean sameChapter = saveChapter == view.chapter();
        if (source instanceof TxtNovelSource) txtSupport.save((TxtNovelSource) source, saveChapter);
        Prefs.setNovelPosition(path, new Prefs.Progress(view.page(), total, view.currentRatio()),
                new Prefs.NovelPosition(saveChapter, count,
                        sameChapter ? view.currentChar() : 0,
                        finished ? 1f : view.chapterFraction(),
                        finished,
                        sameChapter ? view.currentIllustration() : -1, source.orderMode()));
    }

    private void saveReadTime() {
        long start = resumeAt;
        resumeAt = 0;
        if (sessionMode.temporary || !ReadingStats.enabled(this) || !loaded || path == null || start <= 0) return;
        long sec = Math.min(12 * 3600L, (System.currentTimeMillis() - start) / 1000);
        if (sec < 1) return;
        Prefs.addReadSeconds(path, sec);
        ReadingStats.record(this, 2, path, displayTitle(), start, sec, readToEnd && view.isAtEnd());
    }

    private void updateChrome() {
        if (!loaded) return;
        String chapter = view.chapterTitle();
        ReaderTopBar.setLocation(chapterLabel, chapter == null || chapter.trim().isEmpty()
                ? "第 " + (view.chapter() + 1) + " / " + view.chapterCount() + " 章"
                : chapter.trim().replaceAll("\\s+", " "));
        updateCornerProgress();
        int total = view.pageCount();
        pageInfo.setText((view.page() + 1) + " / " + Math.max(1, total));
        if (draggingProgress) return;
        suppressProgressCallback = true;
        progress.setProgress(ReaderProgress.novelValue(view.chapter(), view.chapterFraction(),
                view.chapterCount(), readToEnd && view.isAtEnd()));
        suppressProgressCallback = false;
    }

    private void updateCornerProgress() {
        boolean ready = loaded && view.pageCount() > 0;
        boolean finished = ready && readToEnd && view.isAtEnd();
        int count = view.chapterCount();
        int displayChapter = finished && count > 0 ? count - 1 : view.chapter();
        int percent = ready ? Prefs.NovelPosition.percentAt(
                view.chapter(), count, view.chapterFraction(), finished) : -1;
        ReaderBottomBar.updateProgressLabels(bottomBar, "进度 " + (displayChapter + 1) + " / " + count, percent);
        if (percent == cornerPercent) return;
        cornerPercent = percent;
        if (overallProgress != null) overallProgress.easeTo(Math.max(0, percent) / 100f);
        if (percent >= 0) {
            cornerProgress.setText("已读 " + percent + "% · 剩余 " + (100 - percent) + "%");
        }
        cornerProgress.setVisibility(percent >= 0 ? View.VISIBLE : View.INVISIBLE);
    }

    @Override public void onChapterScrolled() { updateCornerProgress(); }

    @Override public void onScrollReachedBookEnd() { confirmBookFinished(); }

    private void confirmBookFinished() {
        if (!loaded || readToEnd || !view.isAtEnd()) return;
        readToEnd = true;
        savePosition();
        updateCornerProgress();
    }

    // ============================================================
    //  Listener
    // ============================================================

    @Override
    public void onPageChanged(int page, int total) {
        updateChrome();
        // 每屏都存一次位置：比 PDF 那边的「翻页才存」更勤，
        // 但小说翻屏极轻（纯文字重绘），写入开销可以接受。
        savePosition();
    }

    @Override
    public void onLayoutDone(int total) {
        updateChrome();
    }

    @Override public void onIllustrationTap(String path) {
        if (source == null || !loaded) return;
        stopAuto();
        view.stopMotion();
        savePosition();
        NovelSource book = source;
        String base = book.bookTitle() != null && !book.bookTitle().isEmpty()
                ? book.bookTitle() + "_" + new File(path).getName() : new File(path).getName();
        ReaderImageViewer.show(this, base, () -> book.readIllustration(path));
    }

    @Override public void onParagraphLongPress(String paragraph) {
        if (paragraph == null || paragraph.isEmpty() || isFinishing() || isDestroyed()) return;
        stopAuto();
        int pad = dp(18);
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.setPadding(pad, dp(12), pad, dp(4));
        TextView tv = Ui.text(this, paragraph, 14.5f, Palette.textMain(this));
        tv.setLineSpacing(0f, 1.4f);
        tv.setTextIsSelectable(true);
        scroll.addView(tv, new android.widget.FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT));
        AppDialogs.builder(this)
                .setTitle("复制段落")
                .setView(scroll)
                .setPositiveButton("复制整段", (d, w) -> {
                    try {
                        android.content.ClipboardManager cm =
                                (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                        if (cm != null) {
                            cm.setPrimaryClip(android.content.ClipData.newPlainText("小说段落", paragraph));
                            toast("已复制到剪贴板");
                        }
                    } catch (Throwable ignored) {
                        toast("复制失败");
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    @Override
    public void onCenterTap() {
        if (stylePanel != null) {
            stylePanel.dismiss();
            return;
        }
        // 自动阅读中，点一下屏幕先停：与 PDF 阅读器「手指一落下就停」同一口径。
        // 不先停的话，这一下只会把工具栏召回来，正文还在自己滚。
        // 停完顺手落一次盘：连续滚动可能停在两屏之间，不等下一次 onPause。
        if (autoRunning) {
            stopAuto();
            savePosition();
        }
        toggleBars();
    }

    /** 换章后的坐标已在 View 内归一化，这里只更新章节和进度。 */
    @Override
    public void onChapterAutoSwitched(int chapter) {
        if (!loaded || path == null) return;
        // 章变了必须存一次位置，否则「读到第二章中段被系统回收」回来会按
        // 上一章的屏号去定位新章 —— 位置会歪到别处。
        savePosition();
        updateChrome();
    }

    /**
     * 边缘点击 / 横滑请求翻页。
     *
     * <p>⚠️ 走这里而不是让视图自己翻：跨章要换 source 的章号、存进度、刷上下栏，
     * 全是 Activity 的职责。视图只负责「本章还有没有下一屏」。
     */
    @Override
    public void onNextPage() {
        // nextPage() 自己会 stopAuto()：边缘点击 / 甩动翻页时自动阅读就停了
        nextPage();
    }

    @Override
    public void onPrevPage() {
        prevPage();
    }

    // ============================================================
    //  翻页与翻章
    // ============================================================

    private void manualMove() {
        stopAuto();
        spokenChapter = -1;
        NovelSpeechService.stopReading(path);
    }

    @Override public void onManualScroll() { manualMove(); }

    private boolean turnForward() {
        if (view.nextPage()) return true;
        if (!view.isHorizontal() || view.chapter() >= view.chapterCount() - 1) return false;
        view.setChapter(source, view.chapter() + 1);
        return true;
    }

    private void nextPage() {
        if (!loaded || stylePanel != null) return;
        manualMove();
        if (view.isAtEnd()) {
            continueAtBookEnd();
            return;
        }
        if (turnForward() && view.isHorizontal() && view.isAtEnd()) confirmBookFinished();
    }

    private void prevPage() {
        if (!loaded || stylePanel != null) return;
        manualMove();
        if (view.prevPage()) return;
        if (view.isHorizontal() && view.chapter() > 0) {
            view.setChapter(source, view.chapter() - 1);
            view.goToChapterEnd();
        } else if (Prefs.isAutoNext()) {
            confirmVolume(false);
        } else toast("已到书首，可从定位选择上一卷");
    }

    private void continueAtBookEnd() {
        if (!readerResumed) return;
        confirmBookFinished();
        findVolume(true, true);
    }

    private void confirmVolume(boolean forward) {
        findVolume(forward, false);
    }

    private boolean canSwitchVolume(String opened) {
        return readerResumed && loaded && !isFinishing() && !isDestroyed() && opened.equals(path);
    }

    private void findVolume(boolean forward, boolean atBookEnd) {
        if (!readerResumed || !loaded || volumeLookup != null
                || (volumeDialog != null && volumeDialog.isShowing())) return;
        if (tempCopy != null) {
            toast("请从书库打开原文件后再切换同目录文件");
            return;
        }
        String opened = path;
        volumeLookup = new Thread(() -> {
            Thread request = Thread.currentThread();
            File candidate = FolderTools.adjacent(opened, forward, Prefs.SCOPE_NOVEL);
            ui.post(() -> {
                // 等待扫描时可能已离开、换书或回翻。过期结果不能接管当前阅读页。
                if (request != volumeLookup) return;
                volumeLookup = null;
                if (!canSwitchVolume(opened) || stylePanel != null || (atBookEnd && !view.isAtEnd())) return;
                if (candidate == null) {
                    toast(forward ? "没有下一卷" : "没有上一卷");
                } else if (!atBookEnd) {
                    showVolumeConfirmation(opened, forward, candidate);
                } else if (Prefs.isAutoNext()) {
                    switchVolume(candidate);
                } else {
                    volumeDialog = ReaderDialogs.offerAutoNextVolume(this, candidate, () -> {
                        if (!canSwitchVolume(opened) || !view.isAtEnd()) return;
                        Prefs.setAutoNext(true);
                        switchVolume(candidate);
                    });
                }
            });
        }, "novel-sibling");
        volumeLookup.start();
    }

    private void showVolumeConfirmation(String opened, boolean forward, File candidate) {
        String direction = forward ? "下一卷" : "上一卷";
        volumeDialog = AppDialogs.builder(this).setTitle(direction).setMessage(candidate.getName())
                .setPositiveButton("打开", (d, w) -> {
                    if (!canSwitchVolume(opened)) return;
                    switchVolume(candidate);
                }).setNegativeButton("取消", null).show();
    }

    private void switchVolume(File candidate) {
        stopAuto();
        view.stopMotion();
        openBook(candidate.getAbsolutePath(), -1, -1, 0f);
    }

    // ============================================================
    //  上下栏
    // ============================================================

    private void toggleBars() {
        if (!chromeLock.isLocked()) setBarsVisible(!barVisible);
    }

    private final Runnable hideBars = () -> setBarsVisible(false);

    /**
     * 显示/隐藏上下栏，带滑入滑出动画。
     *
     * <p>照 {@link PdfActivity#setBarsVisible} 的做法：直接 GONE 会「啪」地消失，
     * 滑出去柔和得多。两种页面的工具栏手感必须一致，否则切页时很割裂。
     */
    void setBarsVisible(boolean visible) {
        visible &= !chromeLock.isLocked();
        barVisible = visible;
        if (!visible && stylePanel != null) stylePanel.dismiss();
        animateBar(topBar, visible, -1);
        animateBar(bottomBar, visible, 1);
        ReaderTopBar.positionProgress(overallProgress, visible ? statusBarHeight() : 0);
        updateReadingInsets();
        setSystemBarVisible(visible);
        if (visible) scheduleBarHide();
        else ui.removeCallbacks(hideBars);
    }

    /** 状态栏显隐；隐藏时允许上滑临时唤出 */
    private void setSystemBarVisible(boolean visible) {
        if (Build.VERSION.SDK_INT >= 30) {   // api-guard: 30
            android.view.WindowInsetsController c = getWindow().getInsetsController();
            if (c == null) return;
            if (visible) {
                c.show(android.view.WindowInsets.Type.statusBars());
                c.setSystemBarsBehavior(
                        android.view.WindowInsetsController.BEHAVIOR_DEFAULT);
            } else {
                c.hide(android.view.WindowInsets.Type.statusBars());
                // api-guard: 30
                c.setSystemBarsBehavior(
                        android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            if (visible) getWindow().clearFlags(
                    android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN);
            else getWindow().addFlags(
                    android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN);
        }
        updateStatusBarInk();
    }

    private void updateStatusBarInk() {
        ReaderTopBar.statusInk(this, barVisible ? !Palette.dark(this) : !view.isDarkPaper());
    }

    /**
     * 单条栏的滑入/滑出。
     *
     * @param dir -1 = 顶栏（往屏幕上方出画），+1 = 底栏（往下方出画）
     */
    private void animateBar(final View bar, final boolean visible, final int dir) {
        if (bar == null) return;
        bar.animate().cancel();
        final int h = Math.max(bar.getHeight(), dp(56));
        if (visible) {
            if (bar.getVisibility() == View.VISIBLE && bar.getTranslationY() == 0f) return;
            bar.setVisibility(View.VISIBLE);
            if (bar.getTranslationY() == 0f) bar.setTranslationY(dir * h);   // 首次：先摆到屏外
            bar.animate().translationY(0f).setDuration(220).start();
        } else {
            if (bar.getVisibility() != View.VISIBLE) return;
            bar.animate().translationY(dir * h).setDuration(180)
                    .withEndAction(() -> {
                        // 动画期间可能又被叫回来：核对目标状态再落 GONE
                        if (!barVisible) bar.setVisibility(View.GONE);
                    })
                    .start();
        }
    }

    private void scheduleBarHide() {
        ui.removeCallbacks(hideBars);
        long delay = Math.max(0, Prefs.getAutoHideSec()) * 1000L;
        if (barVisible && stylePanel == null && !draggingProgress && delay > 0 && !chromeLock.isLocked())
            ui.postDelayed(hideBars, delay);
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus) { ui.removeCallbacks(hideBars); if (study != null) study.reset(); }
        else if (chromeLock != null) {
            if (chromeLock.isLocked()) setSystemBarVisible(false);
            else scheduleBarHide();
        }
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN && barVisible
                && (ReaderBottomBar.containsY(topBar, event.getY())
                        || ReaderBottomBar.containsY(bottomBar, event.getY()))) scheduleBarHide();
        return super.dispatchTouchEvent(event);
    }

    // ============================================================
    //  菜单 / 目录
    // ============================================================

    private void showToc() {
        if (!loaded || source == null) return;
        stopAuto();
        NovelSource book = source;
        ReaderSearch.chapters(this, book, view.chapter(), chapter -> jumpToText(book, chapter, 0),
                () -> toggleChapterOrder(book));
    }

    private void toggleChapterOrder(NovelSource book) {
        if (!loaded || source != book || !book.canReorder()) return;
        view.stopMotion();
        int raw = book.fileIndex(view.chapter());
        int character = view.currentChar(), illustration = view.currentIllustration();
        loaded = false;
        readToEnd = false;
        NovelSpeechService.stopReading();
        book.useOriginalOrder(!book.originalOrder());
        study.bind(book, sessionMode.temporary);
        view.reorderChapters(book, book.readingIndex(raw));
        view.seekToPosition(character, illustration);
        loaded = true;
        savePosition();
        updateChrome();
        showToc();
    }

    private void searchBook() {
        if (!loaded || source == null) return;
        stopAuto();
        NovelSource book = source;
        ReaderSearch.ask(this, "搜索小说正文", query -> ReaderSearch.run(this, query,
                () -> ReaderSearch.novel(book, query),
                hit -> jumpToText(book, hit.chapter, hit.offset)));
    }

    private void jumpToText(NovelSource book, int chapter, int offset) {
        if (source != book || !loaded) return;
        study.reset();
        manualMove();
        rememberChapter();
        readToEnd = false;
        view.setChapter(book, chapter);
        if (offset > 0) view.seekToChar(offset);
        savePosition();
        updateChrome();
    }

    private void chooseEncoding() {
        if (!NovelSource.isTxt(path)) return;
        stopAuto();
        final String target = path;
        new TxtEncodingDialog(this, new File(target), Prefs.txtEncoding(target), encoding -> {
            if (!target.equals(path)) return;
            if (loaded && encoding == Prefs.txtEncoding(target)) return;
            openBook(target, -1, -1, 0f, encoding, true);
        }, () -> { if (!loaded) showError("无法打开这个 TXT，可继续尝试其他编码。"); }).show();
    }

    private void showLocation() {
        AppDialogs.builder(this).setTitle("小说定位")
                .setItems(new String[]{"目录", "搜索小说正文", "上一卷", "下一卷", "角色与关键词"}, (d, which) -> {
                    if (which == 0) showToc();
                    else if (which == 1) searchBook();
                    else if (which == 4) study.keywords((c, o) -> jumpToText(source, c, o));
                    else confirmVolume(which == 3);
                }).setNegativeButton("取消", null).show();
    }

    private void showMenu() {
        java.util.List<String> items = new java.util.ArrayList<>();
        java.util.List<Runnable> actions = new java.util.ArrayList<>();
        if (loaded) {
            NovelSource book = source;
            items.add("字数与剩余时间");
            actions.add(() -> study.summary(readToEnd && view.isAtEnd(), (c, o) -> jumpToText(book, c, o)));
            items.add("角色与关键词");
            actions.add(() -> study.keywords((c, o) -> jumpToText(book, c, o)));
            items.add(NovelSpeechService.active(path) ? "朗读控制" : "本地朗读");
            actions.add(this::speechControls);
            items.add("阅读背景与纹理");
            actions.add(() -> background.show(PICK_PAPER));
            if (book instanceof TxtNovelSource) {
                items.add("TXT 智能净化");
                actions.add(() -> smartClean((TxtNovelSource) book));
                items.add("检查 TXT 追加章节");
                actions.add(() -> {
                    if (new File(path).length() == ((TxtNovelSource) book).byteCount) {
                        toast("没有新增内容"); return;
                    }
                    openBook(path, -1, -1, 0f);
                });
            }
        }
        java.util.List<NovelSource.Illustration> pics = (loaded && source != null)
                ? source.illustrations(view.chapter()) : java.util.Collections.emptyList();
        if (!pics.isEmpty()) {
            items.add("本章插图（" + pics.size() + " 张）");
            actions.add(() -> showChapterIllustrations(pics));
        }
        if (loaded && !sessionMode.temporary && folder != null && folder.available) {
            items.add(folder.enabled() ? "取消本目录阅读方式" : "本目录记住阅读方式");
            actions.add(() -> {
                if (folder.enabled()) {
                    folder.clear();
                    view.setHorizontal(Prefs.isNovelHorizontal());
                    updateChrome();
                    toast("已恢复全局阅读方式");
                } else {
                    folder.save(!view.isHorizontal(), false, false, 1f);
                    toast("已启用本目录阅读方式");
                }
            });
        }
        if (loaded && !sessionMode.temporary) jumps.menu(items, actions, path, false, this::restoreJump);
        if (loaded) sessionMode.menu(items, actions, () -> {
            resumeAt = System.currentTimeMillis();
            study.bind(source, false);
            if (source instanceof TxtNovelSource && !Prefs.isTransientPath(path))
                txtSupport.startRecording(this, (TxtNovelSource) source, Prefs.txtEncoding(path));
            recordOpened(path);
            savePosition();
            title.setText(displayTitle());
            toast("已开始正常记录");
        });
        items.add("文件信息");
        actions.add(this::showFileInfo);
        if (NovelSource.isTxt(path)) {
            items.add("TXT 编码");
            actions.add(this::chooseEncoding);
            items.add("TXT 净化规则");
            actions.add(this::openCleanerDialog);
            items.add("TXT 分章规则");
            actions.add(this::openChapterRulesDialog);
        }
        items.add(Prefs.isAutoNext() ? "关闭读完自动接下一卷" : "开启读完自动接下一卷");
        actions.add(() -> {
            boolean next = !Prefs.isAutoNext();
            Prefs.setAutoNext(next);
            toast(next ? "读完自动接下一卷：开" : "读完自动接下一卷：关");
        });
        AppDialogs.builder(this).setItems(items.toArray(new String[0]), (d, which) -> actions.get(which).run())
                .setNegativeButton("关闭", null).show();
    }

    private void smartClean(TxtNovelSource book) {
        stopAuto();
        txtSupport.options(this, book, cleaned -> {
            if (!loaded || source != book || isFinishing() || isDestroyed()) return;
            NovelSpeechService.stopReading();
            int row = book.sourceRow(view.chapter());
            int character = view.currentChar();
            cleaned.useOriginalOrder(book.originalOrder());
            int ch = cleaned.chapterForRow(row);
            cleaned.setCleaner(NovelTextCleaner.compile(Prefs.getNovelTxtCleaner()));
            loaded = false;
            view.stopMotion();
            source = cleaned;
            readToEnd = false;
            jumps.dismiss();
            view.setChapter(source, ch);
            if (cleaned.sourceRow(ch) == row) view.seekToChar(character);
            loaded = true;
            study.bind(source, sessionMode.temporary);
            savePosition();
            updateChrome();
            toast(cleaned == cleaned.original() ? "已关闭智能净化" : "已应用到本书，原文件未改动");
        });
    }

    private void openCleanerDialog() {
        if (!(source instanceof TxtNovelSource) || !loaded) return;
        stopAuto();
        TxtNovelSource txt = (TxtNovelSource) source;
        int curChapter = view.chapter();
        String rawSample = txt.rawText(curChapter);
        new NovelCleanerDialog(this, rawSample, () -> {
            if (source != txt || isFinishing() || isDestroyed()) return;
            txt.setCleaner(NovelTextCleaner.compile(Prefs.getNovelTxtCleaner()));
            NovelSpeechService.stopReading();
            int ch = view.chapter(), offset = view.currentChar();
            view.reorderChapters(txt, ch);
            view.seekToChar(offset);
            study.bind(txt, sessionMode.temporary);
            savePosition();
            updateChrome();
        }).show();
    }

    private void openChapterRulesDialog() {
        if (!(source instanceof TxtNovelSource) || !loaded) return;
        stopAuto();
        TxtNovelSource txt = (TxtNovelSource) source;
        String sample = txt.sampleRawForChapterPreview(16384);
        String currentPath = path;
        TxtNovelSource.Encoding enc = Prefs.txtEncoding(currentPath);
        new NovelChapterRulesDialog(this, sample, () -> {
            if (isFinishing() || isDestroyed() || !currentPath.equals(path)) return;
            openBook(currentPath, 0, 0, 0f, enc, false);
            toast("已按新分章规则重新识别目录");
        }).show();
    }

    private void showChapterIllustrations(java.util.List<NovelSource.Illustration> pics) {
        if (pics.size() == 1) {
            onIllustrationTap(pics.get(0).path);
            return;
        }
        String[] labels = new String[pics.size()];
        for (int i = 0; i < pics.size(); i++) {
            labels[i] = "插图 " + (i + 1) + " · " + new File(pics.get(i).path).getName();
        }
        AppDialogs.builder(this).setTitle("本章插图（点击可查看并保存到手机）")
                .setItems(labels, (d, which) -> onIllustrationTap(pics.get(which).path))
                .setNegativeButton("关闭", null).show();
    }

    private void pickReadingMode() {
        AppDialogs.builder(this).setTitle("阅读方式")
                .setSingleChoiceItems(new String[]{"上下连续滚动", "左右翻页"}, view.isHorizontal() ? 1 : 0,
                        (dialog, option) -> {
                            stopAuto();
                            boolean horizontal = option == 1;
                            if (folder != null && folder.enabled()) {
                                if (!sessionMode.temporary) folder.save(!horizontal, false, false, 1f);
                            } else Prefs.setNovelHorizontal(horizontal);
                            view.setHorizontal(horizontal);
                            savePosition();
                            updateChrome();
                            dialog.dismiss();
                        })
                .setNegativeButton("取消", null).show();
    }

    private static final int PICK_FONT = 1101;
    private NovelStylePanel stylePanel;

    private void runReadingAction(Runnable action) {
        if (stylePanel != null) stylePanel.dismiss();
        action.run();
    }

    private void pickStyle(int activeAction) {
        if (stylePanel != null) {
            stylePanel.dismiss();
            return;
        }
        if (!loaded) return;
        stopAuto();
        view.stopMotion();
        savePosition();
        ui.removeCallbacks(hideBars);
        View pageControls = findViewById(R.id.reader_page_controls);
        View style = findViewById(activeAction);
        pageControls.setVisibility(View.GONE);
        progress.setEnabled(false);
        style.setSelected(true);
        stylePanel = new NovelStylePanel(this, view, path, () -> {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            try { startActivityForResult(intent, PICK_FONT); }
            catch (android.content.ActivityNotFoundException e) { toast("系统文件选择器不可用"); }
        }, () -> {
            stylePanel = null;
            pageControls.setVisibility(View.VISIBLE);
            progress.setEnabled(true);
            style.setSelected(false);
            applyBrightness();
            updateStatusBarInk();
            updateChrome();
            savePosition();
            if (barVisible) scheduleBarHide();
        });
        stylePanel.showInline(findViewById(R.id.reader_style_slot), currentBrightness(), this::previewBrightness);
    }

    @Override protected void contentResult(int request, int result, Intent data) {
        if (request == PICK_PAPER && result == RESULT_OK && data != null && data.getData() != null)
            background.load(data.getData(), PICK_PAPER);
        if (request == PICK_FONT && stylePanel != null && result == RESULT_OK && data != null && data.getData() != null)
            stylePanel.importFont(data.getData());
    }

    private void showFileInfo() {
        if (source == null) return;
        File f = new File(path);
        String info = "书名：" + displayTitle()
                + "\n格式：" + source.kind().toUpperCase(java.util.Locale.US)
                + "\n大小：" + Util.size(f.length())
                + "\n章数：" + source.chapterCount()
                + "\n路径：" + path;
        AppDialogs.builder(this)
                .setTitle("文件信息")
                .setMessage(info)
                .setPositiveButton("好", null)
                .show();
    }

    // ============================================================
    //  工具行（1.24.0）：跳转 / 亮度 / 自动滚动
    // ============================================================

    private void applyBrightness() {
        previewBrightness(currentBrightness());
    }

    private void previewBrightness(float value) {
        if (dimView == null) return;
        float alpha = 1f - Math.max(0.2f, Math.min(1f, value));
        dimView.setAlpha(alpha);
        dimView.setVisibility(alpha <= 0.001f ? View.GONE : View.VISIBLE);
    }

    /** 当前生效的亮度（按书优先，回退全局）——与 PDF 同一口径 */
    private float currentBrightness() {
        Float perDoc = Prefs.getBrightnessFor(path);
        return perDoc != null ? perDoc : Prefs.getBrightness();
    }

    // ============================================================
    //  自动阅读
    // ============================================================

    private int spokenChapter = -1, spokenOffset;
    void spoken(NovelSource book, int chapter, int offset) {
        if (source != book || !loaded || isFinishing() || isDestroyed()) return;
        spokenChapter = chapter;
        spokenOffset = offset;
        if (readerResumed && stylePanel == null) followSpeech();
    }

    private void followSpeech() {
        if (spokenChapter < 0 || !loaded) return;
        int ch = spokenChapter;
        spokenChapter = -1;
        readToEnd = false;
        if (view.chapter() != ch) view.setChapter(source, ch);
        view.seekToChar(spokenOffset);
        updateChrome();
        savePosition();
    }

    private void speechControls() {
        if (!loaded) return;
        stopAuto();
        study.reset();
        android.content.SharedPreferences prefs = getSharedPreferences("novel_speech_v1", 0);
        boolean active = NovelSpeechService.active(path);
        float speed = prefs.getFloat("speed", 1f);
        int minutes = prefs.getInt("minutes", 0);
        java.util.Locale[] languages = {java.util.Locale.SIMPLIFIED_CHINESE, java.util.Locale.TRADITIONAL_CHINESE,
                java.util.Locale.US, java.util.Locale.JAPAN, java.util.Locale.KOREA, java.util.Locale.getDefault()};
        String[] names = {"普通话", "中文（繁体）", "英语", "日语", "韩语", "跟随系统语言"};
        int lang = Math.max(0, Math.min(names.length - 1, prefs.getInt("lang", 0)));
        String timer = minutes == -1 ? "读完本章" : minutes == 0 ? "不定时" : minutes + " 分钟";
        String[] options = {"语速   " + speed + " 倍", "定时   " + timer,
                "语音   " + names[lang] + (active ? "（下次生效）" : ""), "系统语音设置"};
        AlertDialog.Builder dialog = AppDialogs.builder(this).setTitle(active ? "朗读控制" : "本地朗读")
                .setItems(options, (d, i) -> {
                    if (i == 0) {
                        float[] rates = {.5f, .75f, 1f, 1.25f, 1.5f, 1.75f, 2f};
                        String[] labels = new String[rates.length];
                        for (int j = 0; j < rates.length; j++) labels[j] = rates[j] + " 倍";
                        AppDialogs.builder(this).setTitle("朗读语速").setItems(labels, (dlg, n) -> {
                            prefs.edit().putFloat("speed", rates[n]).apply();
                            NovelSpeechService.setSpeed(rates[n]);
                            speechControls();
                        }).show();
                    } else if (i == 1) {
                        int[] times = {0, -1, 5, 10, 15, 30, 45, 60};
                        AppDialogs.builder(this).setTitle("定时停止")
                                .setItems(new String[]{"不定时", "读完本章", "5 分钟", "10 分钟", "15 分钟",
                                        "30 分钟", "45 分钟", "60 分钟"}, (dlg, n) -> {
                                    prefs.edit().putInt("minutes", times[n]).apply();
                                    NovelSpeechService.setTimer(times[n]);
                                    speechControls();
                                }).show();
                    } else if (i == 2) {
                        AppDialogs.builder(this).setTitle("选择离线语音").setSingleChoiceItems(names, lang, (dlg, n) -> {
                            prefs.edit().putInt("lang", n).apply();
                            dlg.dismiss();
                            speechControls();
                        }).show();
                    } else {
                        try { startActivity(new Intent("com.android.settings.TTS_SETTINGS")); }
                        catch (RuntimeException missing) { toast("请到系统设置中搜索文字转语音"); }
                    }
                }).setNegativeButton("关闭", null);
        if (active) {
            dialog.setNeutralButton("停止", (d, w) -> NovelSpeechService.stopReading(path));
            dialog.setPositiveButton(NovelSpeechService.playing() ? "暂停" : "继续",
                    (d, w) -> NovelSpeechService.toggle());
        } else {
            dialog.setPositiveButton("开始朗读", (d, w) -> {
                if (!loaded) return;
                view.stopMotion();
                NovelSpeechService.start(this, source, path, sessionMode.temporary ? "临时朗读" : displayTitle(),
                        view.chapter(), view.currentChar(), languages[lang], speed, minutes);
            });
        }
        dialog.show();
    }

    private void showAutoControls() {
        if (!loaded || source == null) return;
        ui.removeCallbacks(hideBars);
        String speedTitle = view.isHorizontal() ? "自动翻页速度" : "自动滚动速度";
        AlertDialog.Builder controls = AppDialogs.builder(this)
                .setTitle(speedTitle + (sleepMinutes > 0 ? " · " + sleepMinutes + " 分钟定时" : ""))
                .setSingleChoiceItems(AUTO_SPEED_LABELS, Prefs.getNovelAutoSpeed(), (d, which) -> {
                    Prefs.setNovelAutoSpeed(which);
                    if (autoRunning) {
                        view.removeCallbacks(autoTick);
                        scheduleAutoTick();
                    }
                })
                .setNegativeButton("关闭", null)
                .setNeutralButton("定时停止", (d, w) -> pickSleepTimer());
        if (autoRunning) controls.setPositiveButton("暂停自动阅读", (d, w) -> stopAuto());
        else controls.setPositiveButton("开始自动阅读", (d, w) -> startAuto());
        controls.show().setOnDismissListener(d -> {
            if (barVisible) scheduleBarHide();
        });
    }

    /**
     * 「自动 / 暂停」开关。
     *
     * <p>⚠️ 时间轴复用 {@link AutoScroller}，**不另写定时器**：那套规则
     * （绝对时间轴 + 单帧封顶 + 外部改动重立锚点）是 1.14.0~1.14.2 三次
     * 真机反馈才调稳的，重写一遍必然把同样的坑再踩一次。
     */
    private void pickSleepTimer() {
        int[] minutes = {0, 1, 5, 10, 20, 30, 60};
        String[] labels = {"不定时", "1 分钟", "5 分钟", "10 分钟", "20 分钟", "30 分钟", "60 分钟"};
        int selected = 0;
        for (int i = 0; i < minutes.length; i++) if (minutes[i] == sleepMinutes) selected = i;
        AppDialogs.builder(this).setTitle("定时停止自动阅读")
                .setSingleChoiceItems(labels, selected, (d, index) -> {
                    sleepMinutes = minutes[index];
                    armSleepTimer();
                    d.dismiss();
                    showAutoControls();
                }).setNegativeButton("取消", null).show();
    }

    private void armSleepTimer() {
        ui.removeCallbacks(sleepStop);
        if (autoRunning && sleepMinutes > 0) ui.postDelayed(sleepStop, sleepMinutes * 60_000L);
    }

    private void startAuto() {
        NovelSpeechService.stopReading(path);
        if (autoRunning || !loaded || source == null) return;
        view.stopMotion();
        if (!view.isHorizontal()) autoScroller = new AutoScroller();
        autoRunning = true;
        armSleepTimer();
        if (autoBtn != null) autoBtn.setText("调速");
        // 自动滚动期间把栏收起来：读的人不需要两条工具条挡着正文
        setBarsVisible(false);
        scheduleAutoTick();
    }

    private void scheduleAutoTick() {
        autoTravel = 0f;
        if (view.isHorizontal()) view.postDelayed(autoTick, AUTO_PAGE_INTERVAL_MS[Prefs.getNovelAutoSpeed()]);
        else {
            autoScroller.start(0f);
            view.postOnAnimation(autoTick);
        }
    }

    private void stopAuto() {
        ui.removeCallbacks(sleepStop);
        if (!autoRunning) return;
        autoRunning = false;
        view.removeCallbacks(autoTick);
        if (autoScroller != null) { autoScroller.reset(); autoScroller = null; }
        if (autoBtn != null) autoBtn.setText("自动");
    }

    /**
     * 自动滚动的每一帧。
     *
     * <p>⚠️ 用 {@code postOnAnimation} 而不是 {@code postDelayed}：后者跟着
     * 主线程消息队列的节奏，抖动会被时间轴当成「卡顿」去追，观感一抽一抽的。
     * 与 {@code PdfActivity} 的自动阅读同一做法。
     */
    private final Runnable autoTick = new Runnable() {
        @Override public void run() {
            if (!autoRunning || !loaded) return;
            if (view.isHorizontal()) {
                if (turnForward()) {
                    if (view.isAtEnd()) confirmBookFinished();
                    view.postDelayed(this, AUTO_PAGE_INTERVAL_MS[Prefs.getNovelAutoSpeed()]);
                    return;
                }
            } else if (autoScroller != null && view.canScrollForward()) {
                int chapter = view.chapter();
                AutoScroller.Step step = autoScroller.advance(System.nanoTime(), autoTravel,
                        AUTO_DP_PER_SEC[Prefs.getNovelAutoSpeed()] * getResources().getDisplayMetrics().density,
                        Float.MAX_VALUE);
                view.scrollFromAuto(step.scrollY - autoTravel);
                autoTravel = step.scrollY;
                if (view.canScrollForward()) {
                    if (chapter != view.chapter()) {
                        autoTravel = 0f;
                        autoScroller.start(0f);
                    }
                    view.postOnAnimation(this);
                    return;
                }
            }
            stopAuto();
            if (view.isAtEnd()) continueAtBookEnd();
        }
    };

    // ============================================================
    //  生命周期
    // ============================================================

    private void showLoading(boolean on, String text) {
        View panel = findViewById(R.id.loading_panel);
        if (panel == null) return;
        panel.setVisibility(on ? View.VISIBLE : View.GONE);
        TextView t = findViewById(R.id.loading_text);
        if (t != null && text != null) t.setText(text);
    }

    private Prefs.NovelStyle appliedResumeStyle;

    @Override protected boolean privateContent() { return PrivacyScope.hidden(path); }

    @Override protected void resumeContent() {
        readerResumed = true;
        followSpeech();
        ui.removeCallbacks(paceTick);
        ui.post(paceTick);
        if (loaded && source instanceof TxtNovelSource && stylePanel == null
                && !sessionMode.temporary && !NovelSpeechService.active(path)
                && new File(path).length() > ((TxtNovelSource) source).byteCount)
            openBook(path, -1, -1, 0f);
        if (favorite != null) favorite.refresh();
        if (chromeLock.isLocked()) setSystemBarVisible(false);
        // https://developer.android.com/develop/background-work/background-tasks/awake/screen-on
        int keepScreenOn = android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
        if (Prefs.isKeepOn()) getWindow().addFlags(keepScreenOn); else getWindow().clearFlags(keepScreenOn);
        resumeAt = loaded ? System.currentTimeMillis() : 0;
        if (loaded && view != null && stylePanel == null) {
            Prefs.NovelStyle latest = Prefs.effectiveNovelStyle(path);
            if (!latest.same(appliedResumeStyle)) {
                appliedResumeStyle = latest;
                view.applyTextStyle(latest);
                view.relayout();
                view.invalidate();
            }
        }
    }

    @Override
    protected void onPause() {
        if (!hasContent()) { super.onPause(); return; }
        super.onPause();
        readerResumed = false;
        study.reset();
        ui.removeCallbacks(paceTick);
        volumeLookup = null;
        stopAuto();
        savePosition();
        saveReadTime();
        ui.removeCallbacks(hideBars);
    }

    @Override
    protected void onDestroy() {
        if (stylePanel != null) stylePanel.dismiss();
        if (volumeDialog != null) volumeDialog.dismiss();
        if (study != null) study.close();
        if (background != null) background.close();
        if (txtSupport != null) txtSupport.cancel();
        if (isFinishing()) NovelSpeechService.stopReading(path);
        super.onDestroy();
        ui.removeCallbacks(hideBars);
        if (source != null) {
            try { source.close(); } catch (Throwable ignored) { }
            source = null;
        }
        // ⚠️ 清掉自己拷出来的临时副本（1.24.0）：外部打开时我们制造的垃圾，
        // 不删会一直堆在 cacheDir 里。只删「我们自己拷的那一个」，
        // 绝不碰用户原文件——判据是 tempCopy 这个字段本身。
        // 冷启动还有 Util.purgeStaleCacheCopies 兜「进程被杀没来得及删」的。
        if (tempCopy != null && isFinishing()) {
            Util.deleteQuietly(tempCopy);
            tempCopy = null;
        }
    }

    @Override
    public void onBackPressed() {
        if (!contentReady()) { finish(); return; }
        if (stylePanel != null) {
            stylePanel.dismiss();
            return;
        }
        savePosition();
        finish();
    }

    /** 外部（文件管理器 / 其他应用）打开小说时走这条 */
    @Override
    protected void switchContent(Intent intent) {
        if (intent == null) return;
        if (stylePanel != null) stylePanel.dismiss();
        if (volumeDialog != null) volumeDialog.dismiss();
        volumeLookup = null;
        manualMove();
        savePosition();
        saveReadTime();
        // 在切换路径之前关闭旧书的进度写入，避免刷新时把旧章号存入新书。
        loaded = false;
        study.close();
        if (txtSupport != null) txtSupport.cancel();
        setIntent(intent);
        sessionMode = new ReadingSession(this, null);
        // 换书前先清掉上一本留下的缓存副本（1.24.0）。
        // 不清的话 tempCopy 会被新副本覆盖，旧那份就再没人认领，
        // 只能等冷启动 purgeStaleCacheCopies 兜——一条几 MB 的垃圾躺在缓存里。
        if (tempCopy != null) {
            Util.deleteQuietly(tempCopy);
            tempCopy = null;
        }
        // 新书不一定还有原名可查，别把上一本的书名带过来
        titleOverride = null;
        // 1.24.0：与 onCreate 同一套三条路。同一页再被塞一个 Uri（另一个应用
        // 「用…打开」）时，原来只看 EXTRA_PATH，Uri 会被静默丢掉。
        String p = intent.getStringExtra(EXTRA_PATH);
        if (p != null && !p.isEmpty()) {
            path = Util.canonicalPath(p);
            openBook(path, -1, -1, 0f);
            return;
        }
        Uri u = intent.getData();
        if (u != null) openFromUri(u);
    }
    private ReaderFolder folder;
    private final JumpHistory jumps = new JumpHistory(this);
    private void rememberChapter() {
        if (sessionMode.temporary || !loaded || source == null || view.pageCount() <= 0) return;
        final String book = path;
        jumps.remember(book, false, new JumpPoint(view.chapter(), view.chapterFraction(),
                readToEnd && view.isAtEnd(), source.fileIndex(view.chapter()), view.currentChar(),
                view.currentIllustration()), p -> { if (book.equals(path)) restoreJump(p); });
    }

    private void restoreJump(JumpPoint p) {
        study.reset();
        if (!loaded || source == null || p.raw < 0 || p.raw >= source.chapterCount()) return;
        manualMove();
        view.stopMotion();
        int chapter = source.readingIndex(p.raw);
        readToEnd = false;
        view.setChapter(source, chapter);
        if (p.done && chapter == source.chapterCount() - 1) {
            view.goToChapterEnd();
            readToEnd = true;
        } else view.seekToPosition(p.character, p.illustration);
        updateChrome();
        savePosition();
    }

    private ReadingSession sessionMode;
}
