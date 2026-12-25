package com.rita.pdftool;

/**
 * PDF / 漫画阅读器的纯 Java 几何排版与定位计算内核（零 Android 依赖，可在 PC 侧直接单测）。
 *
 * <p>集中维护纵向连续布局、页码二分查找、视口坐标命中、页内比例与全书进度换算、
 * 以及末页判定，确保 {@link PdfView} 各路径使用同一套数学基准。
 */
final class PdfPageLayout {

    interface RatioProvider {
        float ratioOf(int page);
    }

    interface GapProvider {
        float gapBefore(int page);
    }

    private PdfPageLayout() { }

    /**
     * 计算纵向连续滚动下每页的顶部偏移与高度，返回总文档高度 {@code contentH}。
     */
    static float computeVertical(int pageCount, float viewWidth, float gapPx,
                                 RatioProvider ratios, GapProvider gaps,
                                 float[] outTops, float[] outHeights) {
        if (pageCount <= 0 || outTops == null || outHeights == null) return 0f;
        float vw = Math.max(viewWidth, 1f);
        float y = gapPx;
        for (int i = 0; i < pageCount; i++) {
            float h = vw * ratios.ratioOf(i);
            outHeights[i] = h;
            outTops[i] = y;
            y += h;
            if (i + 1 < pageCount) y += gaps.gapBefore(i + 1);
        }
        return y + gapPx;
    }

    /** 二分查找包含文档坐标 {@code docY} 的最后一段 {@code top <= docY} 页号。 */
    static int pageIndexAt(float[] pageTops, int pageCount, float docY) {
        if (pageTops == null || pageCount <= 0) return 0;
        int limit = Math.min(pageCount, pageTops.length);
        int lo = 0, hi = limit - 1, p = 0;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (pageTops[mid] <= docY) {
                p = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return p;
    }

    /** 计算纵向模式下当前视口顶部对应的 {页码, 页内偏移比例 0~1}。 */
    static float[] verticalPosition(float[] pageTops, float[] pageHeights, int pageCount,
                                    float scrollY, float scale) {
        if (pageCount <= 0 || pageTops == null || pageHeights == null) return new float[]{0f, 0f};
        float coords = scrollY / Math.max(scale, 0.01f);
        int p = pageIndexAt(pageTops, pageCount, coords);
        if (p >= pageTops.length || p >= pageHeights.length) return new float[]{0f, 0f};
        float h = Math.max(1f, pageHeights[p]);
        float off = (coords - pageTops[p]) / h;
        return new float[]{p, Math.max(0f, Math.min(1f, off))};
    }

    /** 将 {页码, 页内偏移比例} 换算为纵向滚动坐标（未 clamp）。 */
    static float scrollForPosition(float[] pageTops, float[] pageHeights, int page, float ratio, float scale) {
        if (pageTops == null || pageHeights == null || page < 0 || page >= pageTops.length || page >= pageHeights.length) {
            return 0f;
        }
        float h = Math.max(1f, pageHeights[page]);
        float r = Math.max(0f, Math.min(1f, ratio));
        return (pageTops[page] + h * r) * scale;
    }

    static float clampScroll(float scrollY, float contentH, float scale, float viewHeight) {
        float max = Math.max(0f, contentH * scale - viewHeight);
        return Math.max(0f, Math.min(max, scrollY));
    }

    static boolean isAtEnd(boolean vertical, int pageCount, int current,
                           float contentH, float scrollY, float scale, float viewHeight) {
        if (pageCount <= 0) return false;
        if (!vertical) return current >= pageCount - 1;
        float max = Math.max(0f, contentH * scale - viewHeight);
        if (max <= 0f) return true;
        return scrollY >= max - 1.5f;
    }

    static int overallPercent(boolean vertical, int pageCount, int current,
                              float contentH, float scrollY, float scale) {
        if (pageCount <= 1) return 0;
        if (!vertical || contentH <= 0f) {
            float p = current / (float) (pageCount - 1);
            return Math.max(0, Math.min(100, Math.round(p * 100f)));
        }
        float coords = scrollY / Math.max(scale, 0.01f);
        float pos = Math.max(0f, Math.min(contentH, coords));
        int pct = Math.round(pos / contentH * 100f);
        return Math.max(0, Math.min(100, pct));
    }

    /** 纵向模式下判断视口点 (vx, vy) 命中的页码，未落在页面矩形内返回 -1。 */
    static int verticalPageAtPoint(float[] pageTops, float[] pageHeights, int pageCount,
                                   float vw, float scrollY, float scale, float vx, float vy) {
        if (pageTops == null || pageHeights == null || pageCount <= 0 || vw <= 0f) return -1;
        float docY = (scrollY + vy) / Math.max(scale, 0.01f);
        int p = pageIndexAt(pageTops, pageCount, docY);
        if (p < 0 || p >= pageCount || p >= pageTops.length || p >= pageHeights.length) return -1;
        float top = pageTops[p] * scale - scrollY;
        float pw = vw * scale;
        float ph = pageHeights[p] * scale;
        float left = (vw - pw) / 2f;
        return (vx >= left && vx <= left + pw && vy >= top && vy <= top + ph) ? p : -1;
    }

    /** 横向模式下判断视口点 (vx, vy) 是否落在当前页内容矩形内。 */
    static int horizontalPageAtPoint(int current, int pageCount, float vw, float vh,
                                     float ratio, float scale, float offsetX, float vx, float vy) {
        if (pageCount <= 0 || vw <= 0f || vh <= 0f) return -1;
        int p = Math.max(0, Math.min(pageCount - 1, current));
        float availW = vw * 0.96f;
        float availH = vh * 0.96f;
        float safeRatio = Math.max(0.05f, ratio);
        float fitW = Math.min(availW, availH / safeRatio);
        float pw = fitW * scale;
        float ph = pw * safeRatio;
        float left = (vw - pw) / 2f + offsetX;
        float top = (vh - ph) / 2f;
        return (vx >= left && vx <= left + pw && vy >= top && vy <= top + ph) ? p : -1;
    }
}
