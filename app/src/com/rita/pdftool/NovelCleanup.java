package com.rita.pdftool;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** 保守识别。章序按原文件判断，正文相同才去重，不按相同章名过滤。 */
final class NovelCleanup {
    static final int CHAPTER = 1, PARAGRAPH = 2, FOOTER = 4, ALL = 7;
    private static final Pattern AD = Pattern.compile(
            "(?:请(?:大家|各位)?(?:记住|收藏)本站|本站(?:域名|网址)|关注.{0,14}公众号|"
            + "手机用户请|加入.{0,10}(?:书友群|读者群)|本书首发于|最新章节请|"
            + "无弹窗.{0,12}(?:阅读|更新)|(?:https?://|www\\.)\\S+\\.(?:com|net|cn|org)\\b)",
            Pattern.CASE_INSENSITIVE);
    final TxtNovelSource result;
    int chapters, paragraphs, ads;
    private final StringBuilder samples = new StringBuilder();

    NovelCleanup(TxtNovelSource book, int mask) {
        TxtNovelSource raw = book.original();
        int n = raw.chapterCount();
        int[] rows = new int[n];
        String[] bodies = new String[n];
        int size = 0;
        Map<String, Integer> seen = new HashMap<>();
        for (int row = 0; row < n; row++) {
            NovelAnalysis.check();
            String body = raw.fileBody(row);
            String head = raw.volumeHead(row);
            String title = raw.fileTitle(row);
            if ((mask & CHAPTER) != 0 && head == null && body.length() >= 12) {
                Integer first = seen.putIfAbsent(body, row);
                if (first != null) {
                    chapters++;
                    example(title, "与「" + raw.fileTitle(first) + "」正文相同", body);
                    continue;
                }
            }
            if ((mask & (FOOTER | PARAGRAPH)) != 0) {
                String content = head == null ? body : body.substring(head.length());
                String clean = cleanLines(content, title, mask);
                if (clean != content) body = head == null ? clean : (head + "\n" + clean).trim();
            }
            bodies[size] = body;
            rows[size++] = row;
        }
        result = new TxtNovelSource(raw, Arrays.copyOf(rows, size), Arrays.copyOf(bodies, size));
    }

    private String cleanLines(String body, String title, int mask) {
        int end = body.length();
        if ((mask & FOOTER) != 0) {
            for (int i = 0; i < 8 && end > 0; i++) {
                int start = body.lastIndexOf('\n', end - 1) + 1;
                String line = body.substring(start, end).trim();
                if (!line.isEmpty()) {
                    if (line.length() > 180 || !AD.matcher(line).find()) break;
                    ads++;
                    example(title, "章末推广", line);
                }
                end = Math.max(0, start - 1);
            }
        }
        String value = end == body.length() ? body : body.substring(0, end);
        if ((mask & PARAGRAPH) == 0 || value.indexOf('\n') < 0) return value;
        Set<String> seen = new HashSet<>();
        StringBuilder out = null;
        int copied = 0;
        for (int start = 0; start < end;) {
            NovelAnalysis.check();
            int nl = value.indexOf('\n', start);
            int stop = nl == -1 ? end : nl;
            String line = value.substring(start, stop).trim();
            if (line.length() >= 12 && !seen.add(line)) {
                if (out == null) out = new StringBuilder();
                out.append(value, copied, start);
                copied = Math.min(end, stop + 1);
                paragraphs++;
                example(title, "章内重复段", line);
            }
            start = stop + 1;
        }
        return out == null ? value : out.append(value, copied, end).toString().trim();
    }

    private void example(String title, String reason, String text) {
        if (samples.length() > 1600) return;
        int end = Math.min(text.length(), 86);
        if (end < text.length() && Character.isLowSurrogate(text.charAt(end))) end--;
        samples.append("\n\n").append(title).append(" · ").append(reason).append("\n")
                .append(text, 0, end);
        if (end < text.length()) samples.append("…");
    }

    String preview() {
        return "重复章节 " + chapters + " • 重复段落 " + paragraphs + " • 章末推广 " + ads
                + (samples.length() == 0 ? "\n\n所选规则未命中。" : "\n以下为将隐藏的原文示例" + samples);
    }
}
