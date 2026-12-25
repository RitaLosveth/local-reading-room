package com.rita.pdftool;

/**
 * {@link PdfPageLayout} 纯 Java 几何排版与页查找单测。
 */
public final class PdfPageLayoutTest {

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

    public static void main(String[] args) {
        int count = 4;
        float[] tops = new float[count];
        float[] heights = new float[count];
        // 第 2 页和第 3 页之间模拟漫画切片 0 间距
        float contentH = PdfPageLayout.computeVertical(count, 1000f, 20f,
                i -> i == 1 ? 2.0f : 1.5f,
                i -> i == 2 ? 0f : 40f,
                tops, heights);
        check("首页顶部偏移等于 gapPx", Math.abs(tops[0] - 20f) < 0.01f);
        check("第 1 页高度按比例计算", Math.abs(heights[1] - 2000f) < 0.01f);
        check("切片页无间隙紧贴上一页底部", Math.abs(tops[2] - (tops[1] + heights[1])) < 0.01f);
        check("文档总高等于末页底加尾距", Math.abs(contentH - (tops[3] + heights[3] + 20f)) < 0.01f);

        check("二分查找页首命中第 0 页", PdfPageLayout.pageIndexAt(tops, count, 0f) == 0);
        check("二分查找命中第 1 页中部", PdfPageLayout.pageIndexAt(tops, count, tops[1] + 500f) == 1);
        check("二分查找命中末页", PdfPageLayout.pageIndexAt(tops, count, contentH) == 3);

        float scroll = PdfPageLayout.scrollForPosition(tops, heights, 1, 0.5f, 2f);
        float[] pos = PdfPageLayout.verticalPosition(tops, heights, count, scroll, 2f);
        check("滚动坐标与页内比例往返一致", Math.round(pos[0]) == 1 && Math.abs(pos[1] - 0.5f) < 0.001f);

        check("短书一屏内判定已到末尾", PdfPageLayout.isAtEnd(true, 1, 0, 800f, 0f, 1f, 1000f));
        check("长书贴底 1px 容差内判定已到末尾",
                PdfPageLayout.isAtEnd(true, count, 3, contentH, contentH - 1000f - 1.0f, 1f, 1000f));
        check("长书未滚到底不判定末尾",
                !PdfPageLayout.isAtEnd(true, count, 2, contentH, contentH - 1200f, 1f, 1000f));
        check("横向进度按页码精确换算", PdfPageLayout.overallPercent(false, 5, 2, 0f, 0f, 1f) == 50);

        check("纵向点击页内命中对应页码",
                PdfPageLayout.verticalPageAtPoint(tops, heights, count, 1000f, 0f, 1f, 500f, tops[0] + 100f) == 0);
        check("纵向点击页外间隙返回 -1",
                PdfPageLayout.verticalPageAtPoint(tops, heights, count, 1000f, 0f, 1f, 500f, 5f) == -1);
        check("横向点击页内命中当前页",
                PdfPageLayout.horizontalPageAtPoint(2, count, 1000f, 1600f, 1.5f, 1f, 0f, 500f, 800f) == 2);

        System.out.println();
        System.out.println("通过 " + pass + " / " + (pass + fail));
        if (fail > 0) System.exit(1);
    }
}
