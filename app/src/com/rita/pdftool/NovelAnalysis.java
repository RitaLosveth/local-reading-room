package com.rita.pdftool;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 正文索引。与分页器共用 UTF-16 偏移，计数按 Unicode 字母和数字。 */
final class NovelAnalysis {
    private static final int STRIDE = 512;
    final int[] prefix;
    private final int[][] checkpoints;

    NovelAnalysis(NovelSource book) {
        int n = book.chapterCount();
        prefix = new int[n + 1];
        checkpoints = new int[n][];
        for (int i = 0; i < n; i++) {
            check();
            String body = book.text(i);
            int[] marks = checkpoints[i] = new int[body.length() / STRIDE + 1];
            int count = 0;
            for (int j = 0; j < body.length();) {
                if ((j & 16383) == 0) check();
                int cp = body.codePointAt(j);
                int next = j + Character.charCount(cp);
                if (Character.isLetterOrDigit(cp)) count++;
                if (next / STRIDE != j / STRIDE) marks[next / STRIDE] = count;
                j = next;
            }
            prefix[i + 1] = prefix[i] + count;
        }
    }

    static void check() {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException();
    }

    int total() { return prefix[prefix.length - 1]; }
    int chapter(int i) { return prefix[i + 1] - prefix[i]; }

    int position(int chapter, String text, int offset) {
        int end = Math.max(0, Math.min(offset, text.length()));
        if (end > 0 && end < text.length() && Character.isLowSurrogate(text.charAt(end))) end--;
        int block = end / STRIDE;
        int result = prefix[chapter] + checkpoints[chapter][block];
        for (int j = block * STRIDE; j < end;) {
            int cp = text.codePointAt(j);
            if (Character.isLetterOrDigit(cp)) result++;
            j += Character.charCount(cp);
        }
        return result;
    }

    /** 仅累计前台正常向前阅读的区间。跳转、停留过长和快速滑过不作为样本。 */
    static final class Pace {
        long chars, millis;
        private int anchor = -1;
        private long since;
        void reset() { anchor = -1; }
        boolean observe(int position, long now) {
            long elapsed = now - since;
            int delta = position - anchor;
            if (anchor >= 0 && elapsed >= 0 && elapsed <= 120000 && delta >= 0) {
                if (delta < 20 || elapsed < 4000) return false;
                long perMinute = 60000L * delta / elapsed;
                if (perMinute >= 40 && perMinute <= 1800) {
                    if (millis > 3600000) { chars /= 2; millis /= 2; }
                    chars += delta;
                    millis += elapsed;
                    anchor = position;
                    since = now;
                    return true;
                }
            }
            since = now;
            anchor = position;
            return false;
        }
        int speed() {
            return millis < 30000 || chars < 100 ? 0 : (int) Math.round(chars * 60000d / millis);
        }
        String remaining(int words) {
            if (words <= 0) return "已读完";
            int rate = speed();
            if (rate <= 0) return "样本不足";
            int minutes = (int) Math.ceil(words / (double) rate);
            if (minutes <= 1) return "约 1 分钟";
            return minutes < 60 ? "约 " + minutes + " 分钟" : "约 " + minutes / 60 + " 小时"
                    + (minutes % 60 == 0 ? "" : " " + minutes % 60 + " 分钟");
        }
    }

    static final class Match {
        final int chapter;
        int count;
        final List<Integer> offsets = new ArrayList<>();
        Match(int chapter) { this.chapter = chapter; }
    }

    static List<Match> find(NovelSource book, String query) {
        List<Match> matches = new ArrayList<>();
        if (query == null || query.trim().isEmpty()) return matches;
        Pattern literal = Pattern.compile(Pattern.quote(query), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        for (int i = 0; i < book.chapterCount(); i++) {
            check();
            Matcher m = literal.matcher(book.text(i));
            Match chapter = null;
            while (m.find()) {
                if (chapter == null) {
                    chapter = new Match(i);
                    matches.add(chapter);
                }
                if ((chapter.count++ & 1023) == 0) check();
                if (chapter.offsets.size() < 100) chapter.offsets.add(m.start());
            }
        }
        return matches;
    }

    static String context(String text, int start, int length) {
        int left = Math.max(0, start - 26), right = Math.min(text.length(), start + length + 36);
        if (left > 0 && Character.isLowSurrogate(text.charAt(left))) left--;
        if (right < text.length() && Character.isLowSurrogate(text.charAt(right))) right++;
        return (left > 0 ? "…" : "") + text.substring(left, right).replaceAll("\\s+", " ")
                + (right < text.length() ? "…" : "");
    }

    static int speechEnd(String body, int start) {
        int limit = Math.min(start + 180, body.length());
        for (int i = start; i < limit; i++)
            if ("。！？!?\n；".indexOf(body.charAt(i)) >= 0) return i + 1;
        if (limit == body.length()) return limit;
        for (int i = limit - 1; i > start + 80; i--)
            if ("，、,. ".indexOf(body.charAt(i)) >= 0) return i + 1;
        return Character.isLowSurrogate(body.charAt(limit)) ? limit - 1 : limit;
    }
}
