package com.rita.pdftool;

import java.util.SortedSet;
import java.util.TreeSet;

/** User-visible numbers are one-based, internal page indexes are always source indexes. */
final class PageChoices {
    static final int MAX_IMAGES=200, MAX_PDF=30;
    static final int LANDSCAPE=0, SINGLE=1, SPLIT=2;

    static SortedSet<Integer> parse(String spec,int total) {
        return parse(spec,total,MAX_IMAGES);
    }
    static SortedSet<Integer> parse(String spec,int total,int limit) {
        SortedSet<Integer> pages=new TreeSet<>();
        for (String item:spec.replace('，',',').split(",",-1)) {
            String[] range=item.trim().split("-", -1);
            if (range.length>2) throw new IllegalArgumentException();
            int first=Integer.parseInt(range[0].trim());
            int end=range.length==1 ? first : Integer.parseInt(range[1].trim());
            if (first<1 || end<first || end>total || end-first>=limit) throw new IllegalArgumentException();
            for (int i=first-1; i<end; i++) {
                pages.add(i);
                if (pages.size()>limit) throw new IllegalArgumentException();
            }
        }
        return pages;
    }
    static int spreadStart(int page,boolean cover) {
        if (page<=0) return 0;
        int offset=cover ? 1 : 0;
        return page-(page-offset)%2;
    }
    static int count(int page,int total,boolean pair,boolean cover) {
        return !pair || cover && page==0 || page>=total-1 ? 1 : 2;
    }

    static int[] renderSize(float ratio,int edge,int budget) {
        if (!(ratio>0) || !Float.isFinite(ratio) || edge<1 || budget<1) throw new IllegalArgumentException();
        double w=Math.min(edge/Math.max(1d,ratio),Math.sqrt(budget/(double)ratio));
        int width=Math.max(1,Math.min(budget,(int)Math.round(w)));
        int height=Math.max(1,Math.min(Math.min(edge,budget/width),(int)Math.round(w*ratio)));
        return new int[]{width,height};
    }

    /** Keep the original anchor even if it is the second page of a spread. */
    static final class Group {
        final int first, size;

        Group(int anchor,int total,int mode,boolean landscape,boolean cover) {
            boolean pair=mode==LANDSCAPE && landscape;
            first=pair ? spreadStart(anchor,cover) : anchor;
            size=count(first,total,pair,cover);
        }

        int neighbor(boolean forward) { return forward ? first+size : first-1; }
        int sourceAt(int slot,boolean rtl) { return first+(rtl ? size-1-slot : slot); }
    }

    /** Split in display coordinates after cropping and rotation. Preserve the odd pixel. */
    static final class Slice {
        final int left, width, height;
        final boolean split;
        Slice(int w,int h,int degrees,boolean allowSplit,boolean second,boolean rtl) {
            boolean sideways=degrees%180!=0;
            int full=sideways ? h : w;
            height=sideways ? w : h;
            split=allowSplit && full>height;
            left=split && second!=rtl ? full/2 : 0;
            width=!split ? full : left==0 ? full/2 : full-left;
        }
    }
}
