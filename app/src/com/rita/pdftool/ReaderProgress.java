package com.rita.pdftool;

/** The first and last horizontal pages are the two endpoints of the seek bar. */
final class ReaderProgress {
    private ReaderProgress() { }

    static final int NOVEL_TICKS = 1000000;
    static int novelChapter(int tick, int count) {
        return Math.max(0, Math.min(count - 1, (int) (Math.max(0, tick) * (long) count / NOVEL_TICKS)));
    }
    static float novelFraction(int tick, int count) {
        return tick >= NOVEL_TICKS ? 1f : (Math.max(0, tick) * (long) count % NOVEL_TICKS) / (float) NOVEL_TICKS;
    }
    static int novelValue(int chapter, float fraction, int count, boolean done) {
        if (done) return NOVEL_TICKS;
        return (int) Math.min(NOVEL_TICKS - 1, Math.max(0,
                Math.round((chapter + (double) fraction) * NOVEL_TICKS / Math.max(1, count))));
    }

    static int page(int value, int total) {
        if (total <= 1) return 0;
        return Math.round(Math.max(0, Math.min(1000, value)) / 1000f * (total - 1));
    }

    // Each chapter occupies the same share as in NovelPosition.percentAt().
    static int chapter(int value, int chapters) {
        return Math.max(0, Math.min(chapters - 1, (int) ((long) value * chapters / 1000)));
    }

    static float chapterFraction(int value, int chapters) {
        return value >= 1000 ? 1f : ((long) Math.max(0, value) * chapters % 1000) / 1000f;
    }

    // Only a real endpoint can occupy the last tick, even on very long documents.
    static int sliderValue(int page, float fraction, int total, boolean vertical, boolean atEnd) {
        return atEnd ? 1000 : Math.min(999, value(page, fraction, total, vertical));
    }

    static int value(int page, float fraction, int total, boolean vertical) {
        if (total <= 0 || (!vertical && total == 1)) return 0;
        float position = vertical ? (page + fraction) / total : page / (float) (total - 1);
        return Math.round(Math.max(0f, Math.min(1f, position)) * 1000);
    }
}
