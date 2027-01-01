package com.rita.pdftool;

import java.util.Arrays;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Maps reading positions to file positions. Never sort labels separately from chapter contents. */
final class ChapterOrder {
    static final int LEGACY = 0, NUMBERED = 1, ORIGINAL = 2;
    static final String SPACE = "[\\s\\u3000]*";
    static final String NUM = "[0-9０-９〇○零一二三四五六七八九十百千万两兩]{1,10}";
    static final String VOLUME = "第" + SPACE + NUM + SPACE + "卷";
    private static final String MARK = "第" + SPACE + "(" + NUM + ")" + SPACE + "([章节節回篇集话話幕卷册冊部])";
    private static final Pattern IN_NAME = Pattern.compile(MARK);
    private static final Pattern HEAD = Pattern.compile("^" + SPACE + "[【\\[（(]?" + SPACE
            + "(?:(" + VOLUME + ")" + SPACE + "[:：、.\\-—]?" + SPACE + ")?" + MARK);
    private static final Pattern ENGLISH = Pattern.compile(
            "^(?:chapter|chap\\.?|episode|ep\\.?|section)[\\s\\u3000]+([0-9０-９]{1,9})(?![0-9０-９])",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern NUMERIC = Pattern.compile(
            "^[【\\[（(]?([0-9０-９]{1,9})(?:$|[】\\]）)\\s\\u3000.．、:：\\-—])");
    private final int[] order, numbers;
    private boolean changed, numbered;

    ChapterOrder(String[] titles, String[] volumeHeads) {
        int count = titles.length;
        order = new int[count];
        numbers = new int[count];
        String previous = "";
        int start = 0;
        Matcher head = HEAD.matcher(""), en = ENGLISH.matcher(""), numeric = NUMERIC.matcher("");
        for (int i = 0; i < count; i++) {
            order[i] = i;
            String title = titles[i];
            String group = "";
            int number = -1;
            if (head.reset(title).region(0, Math.min(96, title.length())).find()) {
                group = head.group(3);
                if (head.group(1) != null) group = nameKey(head.group(1)) + group;
                number = parse(head.group(2));
            } else if (en.reset(title).find()) {
                group = "en";
                number = parse(en.group(1));
            } else if (numeric.reset(title).find()) {
                group = "#";
                number = parse(numeric.group(1));
            }
            numbers[i] = number;
            if (number >= 0) numbered = true;
            if (number < 0 || !group.equals(previous) || (volumeHeads != null && volumeHeads[i] != null)) {
                sortRun(start, i);
                start = i;
            }
            previous = number < 0 ? "" : group;
        }
        sortRun(start, count);
    }

    private void sortRun(int from, int to) {
        if (to - from < 2 || numbers[from] < 0) return;
        boolean inverted = false;
        for (int i = from + 1; i < to; i++) {
            if (numbers[i] < numbers[i - 1]) { inverted = true; break; }
        }
        if (!inverted) return;
        long[] keys = new long[to - from];
        for (int i = from; i < to; i++) keys[i - from] = ((long) numbers[i] << 32) | i;
        Arrays.sort(keys);
        // Repeated numbers may be volumes restarting at 1 or a chapter in several parts.
        // Without an explicit boundary, retain the author's order for the whole run.
        for (int i = 1; i < keys.length; i++) if ((keys[i] >>> 32) == (keys[i - 1] >>> 32)) return;
        for (int i = from; i < to; i++) order[i] = (int) keys[i - from];
        changed = true;
    }

    boolean differs() { return changed; }
    boolean numbered() { return numbered; }
    int fileIndex(int index) { return index >= 0 && index < order.length ? order[index] : index; }
    int number(int fileIndex) { return numbers[fileIndex]; }
    int readingIndex(int fileIndex) {
        if (changed) for (int i = 0; i < order.length; i++) if (order[i] == fileIndex) return i;
        return fileIndex;
    }

    /** Normalise each filename independently so mixed forms still give a transitive comparator. */
    static String nameKey(String name) {
        String normal = halfWidth(name);
        if (normal.indexOf('第') < 0) return normal;
        Matcher m = IN_NAME.matcher(normal);
        StringBuilder out = null;
        int last = 0;
        while (m.find()) {
            int number = parse(m.group(1));
            if (number < 0) continue;
            if (out == null) out = new StringBuilder(normal.length());
            out.append(normal, last, m.start()).append('第').append(number).append(m.group(2));
            last = m.end();
        }
        return out == null ? normal : out.append(normal, last, normal.length()).toString();
    }

    private static String halfWidth(String text) {
        StringBuilder copy = null;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= '０' && c <= '９') {
                if (copy == null) copy = new StringBuilder(text);
                copy.setCharAt(i, (char) (c - '０' + '0'));
            }
        }
        return copy == null ? text : copy.toString();
    }

    static int parse(String token) {
        if (token.isEmpty() || token.length() > 10) return -1;
        long total = 0, section = 0, digits = 0;
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            int value = "零一二三四五六七八九".indexOf(c);
            if (c >= '0' && c <= '9') value = c - '0';
            if (c >= '０' && c <= '９') value = c - '０';
            if (c == '〇' || c == '○') value = 0;
            if (c == '两' || c == '兩') value = 2;
            if (value >= 0) {
                digits = digits * 10 + value;
            } else if (c == '万') {
                total += (section + digits) * 10000;
                section = digits = 0;
            } else {
                int unit = c == '十' ? 10 : c == '百' ? 100 : c == '千' ? 1000 : 0;
                if (unit == 0) return -1;
                section += Math.max(1, digits) * unit;
                digits = 0;
            }
        }
        long n = total + section + digits;
        return n <= Integer.MAX_VALUE ? (int) n : -1;
    }
}
