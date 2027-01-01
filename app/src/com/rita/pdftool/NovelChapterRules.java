package com.rita.pdftool;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * TXT 小说分章识别扩展与自定义正则规则引擎（纯 Java，零 Android 依赖，PC 侧可直接单测）。
 *
 * <p>保留原有高精准中文 {@code 第…章/节/回/篇/集} 防误判规则为核心，同时可选扩展：
 * <ul>
 *   <li>英文常见章名（{@code Chapter 1} / {@code Prologue} / {@code Epilogue} / {@code Part I} 等）；</li>
 *   <li>中文常见序幕/尾声/番外独立抬头（{@code 序章} / {@code 楔子} / {@code 引子} / {@code 尾声} / {@code 终章} / {@code 后记} / {@code 番外} / {@code 外传}）；</li>
 *   <li>纯数字序号章名（如 {@code 001 标题} / {@code 12. 标题}，默认关闭以免误切正文编号）；</li>
 *   <li>最多 {@link #MAX_RULES} 条用户自定义分章正则表达式。</li>
 * </ul>
 */
final class NovelChapterRules {

    static final int MAX_RULES = 20;
    static final int MAX_PATTERN_LEN = 256;
    private static final String HEADER = "NCR1";

    /** 原有核心中文分章正则（排除「第二天」「第三回合」等正文误判，量词不含「卷」）。 */
    static final Pattern CORE_ZH_CHAPTER = Pattern.compile(
            "^" + ChapterOrder.SPACE + "[【\\[]?(?:" + ChapterOrder.VOLUME
                    + ChapterOrder.SPACE + "[:：、.\\-—]?" + ChapterOrder.SPACE + ")?第"
                    + ChapterOrder.SPACE + ChapterOrder.NUM + ChapterOrder.SPACE
                    + "(?:章.{0,63}|[节節回篇集](?:[\\s\\u3000:：、.．\\-—】\\]].{0,62})?)$");

    /** 英文常见章节抬头（不区分大小写）。 */
    static final Pattern EN_CHAPTER = Pattern.compile(
            "^(?:(?:chapter|chap\\.?|part|section|act|book|episode|ep\\.?)[\\s\\u3000]+(?:[0-9０-９]{1,5}|[ivxlcdm]{1,8}|one|two|three|four|five|six|seven|eight|nine|ten)(?:[\\s\\u3000:：.\\-—].{0,60})?|(?:prologue|epilogue|interlude|preface|foreword|afterword)(?:[\\s\\u3000:：.\\-—].{0,60})?)$",
            Pattern.CASE_INSENSITIVE);

    /** 中文常见序幕/尾声/番外独立抬头（要求到行尾、或后接数字/分隔符，避免把普通正文句误切为章节）。 */
    static final Pattern ZH_SPECIAL_CHAPTER = Pattern.compile(
            "^(?:序章|楔子|引子|序幕|尾声|终章|后记|番外|外传|间章|幕间)(?:[0-9０-９零一二三四五六七八九十百两]{1,4}|[\\s\\u3000:：、.．\\-—（(【\\[].{0,56})?$");

    /** 纯数字序号章名（如 001 初遇、12. 归途、【001】开端；默认关闭，由用户按需开启）。 */
    static final Pattern NUMERIC_CHAPTER = Pattern.compile(
            "^(?:[【\\[]?[0-9０-９]{1,5}[】\\]]?[\\s\\u3000.．、:：\\-—]+\\S.{0,58})$");

    private NovelChapterRules() { }

    static final class Rule {
        final String name;
        final String pattern;
        final boolean enabled;

        Rule(String name, String pattern, boolean enabled) {
            this.name = clamp(name == null ? "" : name.trim(), 64);
            this.pattern = clamp(pattern == null ? "" : pattern.trim(), MAX_PATTERN_LEN);
            this.enabled = enabled;
        }

        Rule withEnabled(boolean next) {
            return new Rule(name, pattern, next);
        }

        String displayName() {
            if (!name.isEmpty()) return name;
            return pattern.length() > 24 ? pattern.substring(0, 24) + "…" : pattern;
        }
    }

    static final class Config {
        boolean englishChapters;
        boolean chineseSpecialHeads;
        boolean numericHeads;
        final List<Rule> rules;

        Config() {
            this(true, true, false, new ArrayList<>());
        }

        Config(boolean englishChapters, boolean chineseSpecialHeads, boolean numericHeads, List<Rule> rules) {
            this.englishChapters = englishChapters;
            this.chineseSpecialHeads = chineseSpecialHeads;
            this.numericHeads = numericHeads;
            this.rules = new ArrayList<>();
            if (rules != null) {
                for (Rule r : rules) {
                    if (r != null && !r.pattern.isEmpty() && this.rules.size() < MAX_RULES) {
                        this.rules.add(r);
                    }
                }
            }
        }

        Config copy() {
            return new Config(englishChapters, chineseSpecialHeads, numericHeads, new ArrayList<>(rules));
        }
    }

    static final class Compiled {
        private final boolean english;
        private final boolean specialZh;
        private final boolean numeric;
        private final List<Pattern> customPatterns;

        Compiled(Config cfg) {
            Config safe = cfg == null ? new Config() : cfg;
            this.english = safe.englishChapters;
            this.specialZh = safe.chineseSpecialHeads;
            this.numeric = safe.numericHeads;
            List<Pattern> list = new ArrayList<>();
            for (Rule r : safe.rules) {
                if (r == null || !r.enabled || r.pattern.isEmpty()) continue;
                try {
                    list.add(Pattern.compile(r.pattern));
                } catch (PatternSyntaxException ignored) { }
            }
            this.customPatterns = list.isEmpty() ? Collections.emptyList() : list;
        }

        /** 创建线程内可复用的匹配器，避免扫描数十万行时反复分配 Matcher。 */
        Session newSession() {
            return new Session(this);
        }

        boolean matchesLine(String trimmedLine) {
            return newSession().matches(trimmedLine);
        }
    }

    static final class Session {
        private final Matcher core = CORE_ZH_CHAPTER.matcher("");
        private final Matcher en;
        private final Matcher specialZh;
        private final Matcher numeric;
        private final Matcher[] custom;

        Session(Compiled compiled) {
            this.en = compiled.english ? EN_CHAPTER.matcher("") : null;
            this.specialZh = compiled.specialZh ? ZH_SPECIAL_CHAPTER.matcher("") : null;
            this.numeric = compiled.numeric ? NUMERIC_CHAPTER.matcher("") : null;
            int n = compiled.customPatterns.size();
            this.custom = n == 0 ? null : new Matcher[n];
            for (int i = 0; i < n; i++) {
                this.custom[i] = compiled.customPatterns.get(i).matcher("");
            }
        }

        boolean matches(String trimmedLine) {
            if (trimmedLine == null || trimmedLine.isEmpty() || trimmedLine.length() > 80) return false;
            if (core.reset(trimmedLine).matches()) return true;
            if (en != null && en.reset(trimmedLine).matches()) return true;
            if (specialZh != null && specialZh.reset(trimmedLine).matches()) return true;
            if (numeric != null && numeric.reset(trimmedLine).matches()) return true;
            if (custom != null) {
                for (Matcher m : custom) {
                    try {
                        if (m.reset(trimmedLine).matches()) return true;
                    } catch (RuntimeException ignored) { }
                }
            }
            return false;
        }
    }

    private static final Compiled DEFAULT_COMPILED = new Compiled(new Config());

    static Compiled defaultCompiled() {
        return DEFAULT_COMPILED;
    }

    static Compiled compile(String serialized) {
        if (serialized == null || serialized.isEmpty()) return DEFAULT_COMPILED;
        return new Compiled(parse(serialized));
    }

    /** 校验自定义分章正则；合法返回 null，否则返回可读错误提示。 */
    static String validatePattern(String pattern) {
        if (pattern == null || pattern.trim().isEmpty()) return "正则表达式不能为空";
        String trimmed = pattern.trim();
        if (trimmed.length() > MAX_PATTERN_LEN) return "正则表达式不能超过 " + MAX_PATTERN_LEN + " 个字符";
        try {
            Pattern p = Pattern.compile(trimmed);
            if (p.matcher("").matches()) return "正则表达式不能匹配空白行";
            return null;
        } catch (PatternSyntaxException e) {
            return "正则表达式有误：" + e.getDescription();
        }
    }

    /** 常用自定义分章模板，供用户一键导入。 */
    static List<Rule> builtinTemplates() {
        List<Rule> list = new ArrayList<>();
        list.add(new Rule("中文数字括号（一、 /（一））",
                "^(?:[（(]?[零一二三四五六七八九十百]{1,5}[）)]|[零一二三四五六七八九十百]{1,5}[、.．\\s　]+\\S.{0,50})$", true));
        list.add(new Rule("方括号章节（【第一章】 / [01]）",
                "^[【\\[].{1,40}[】\\]](?:[\\s\\u3000].{0,36})?$", true));
        list.add(new Rule("Markdown 标题行（# / ## / ###）",
                "^#{1,3}[\\s\\u3000]+\\S.{0,68}$", true));
        list.add(new Rule("日文轻小说（第1話 / プロローグ）",
                "^(?:第[0-9０-９一二三四五六七八九十百]{1,5}[話话幕].{0,55}|プロローグ.*|エピローグ.*)$", true));
        return list;
    }

    static String serialize(Config cfg) {
        if (cfg == null) return "";
        if (cfg.englishChapters && cfg.chineseSpecialHeads && !cfg.numericHeads && cfg.rules.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(128);
        sb.append(HEADER).append('\n');
        sb.append(cfg.englishChapters ? '1' : '0').append(',')
                .append(cfg.chineseSpecialHeads ? '1' : '0').append(',')
                .append(cfg.numericHeads ? '1' : '0');
        for (Rule r : cfg.rules) {
            if (r == null || r.pattern.isEmpty()) continue;
            sb.append('\n')
                    .append(r.enabled ? '1' : '0').append('\t')
                    .append(esc(r.name)).append('\t')
                    .append(esc(r.pattern));
        }
        return sb.toString();
    }

    static Config parse(String raw) {
        if (raw == null || raw.isEmpty()) return new Config();
        String[] lines = raw.split("\n", -1);
        if (lines.length < 2 || !HEADER.equals(lines[0])) return new Config();
        String[] flags = lines[1].split(",", -1);
        boolean en = flags.length <= 0 || !"0".equals(flags[0]);
        boolean zhSpecial = flags.length <= 1 || !"0".equals(flags[1]);
        boolean num = flags.length > 2 && "1".equals(flags[2]);
        List<Rule> rules = new ArrayList<>();
        for (int i = 2; i < lines.length && rules.size() < MAX_RULES; i++) {
            String line = lines[i];
            if (line.isEmpty()) continue;
            String[] cols = line.split("\t", -1);
            if (cols.length < 3) continue;
            boolean enabled = "1".equals(cols[0]);
            String name = unesc(cols[1]);
            String pattern = unesc(cols[2]);
            if (!pattern.isEmpty()) {
                rules.add(new Rule(name, pattern, enabled));
            }
        }
        return new Config(en, zhSpecial, num, rules);
    }

    private static String clamp(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static String esc(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(s.length() + 4);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') sb.append("\\\\");
            else if (c == '\t') sb.append("\\t");
            else if (c == '\n') sb.append("\\n");
            else if (c == '\r') sb.append("\\r");
            else sb.append(c);
        }
        return sb.toString();
    }

    private static String unesc(String s) {
        if (s == null || s.indexOf('\\') < 0) return s == null ? "" : s;
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                if (n == '\\') sb.append('\\');
                else if (n == 't') sb.append('\t');
                else if (n == 'n') sb.append('\n');
                else if (n == 'r') sb.append('\r');
                else sb.append('\\').append(n);
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
