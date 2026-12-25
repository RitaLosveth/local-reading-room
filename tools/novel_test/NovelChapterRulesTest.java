package com.rita.pdftool;

import java.util.Collections;
import java.util.List;

/**
 * TXT 小说分章识别扩展与自定义分章正则单测（纯 Java，零 Android 依赖）。
 */
public final class NovelChapterRulesTest {

    static int pass = 0, fail = 0;

    static void check(String name, boolean ok) {
        if (ok) {
            pass++;
            System.out.println("  ✓ " + name);
        } else {
            fail++;
            System.out.println("  ✗ " + name);
        }
    }

    public static void main(String[] args) {
        System.out.println("=== 英文与中文扩展分章 ===");
        String englishBook = "Prologue\nBefore dawn.\nChapter 1: Awakening\nLine A.\nCHAPTER XII - Finale\nLine B.\nEpilogue\nThe end.";
        TxtNovelSource.Split enSplit = TxtNovelSource.splitChapters(englishBook);
        check("英文书切出 4 章", enSplit.titles.length == 4);
        check("识别 Prologue", "Prologue".equals(enSplit.titles[0]));
        check("识别 Chapter 1", "Chapter 1: Awakening".equals(enSplit.titles[1]));
        check("识别罗马数字 CHAPTER XII", "CHAPTER XII - Finale".equals(enSplit.titles[2]));
        check("识别 Epilogue", "Epilogue".equals(enSplit.titles[3]));

        String zhSpecial = "序章 起始\n内容零\n第一章 正篇\n序章里写得很精彩。\n楔子二\n内容一\n番外：日常\n内容二\n尾声\n结束";
        TxtNovelSource.Split zhSplit = TxtNovelSource.splitChapters(zhSpecial);
        check("中文序章/楔子/番外/尾声切出 5 章且不误切正文句", zhSplit.titles.length == 5);
        check("正文里的「序章里写得很精彩」保留在第一章正文", zhSplit.texts[1].contains("序章里写得很精彩"));

        System.out.println("=== 纯数字序号开关 ===");
        String numBook = "001 初见\n甲\n002 再会\n乙";
        TxtNovelSource.Split numOff = TxtNovelSource.splitChapters(numBook);
        check("默认关闭纯数字分章时不按 001 切章", numOff.titles.length == 1);
        NovelChapterRules.Config numCfg = new NovelChapterRules.Config(true, true, true, Collections.emptyList());
        TxtNovelSource.Split numOn = TxtNovelSource.splitChapters(numBook, new NovelChapterRules.Compiled(numCfg));
        check("开启纯数字分章后切出 2 章", numOn.titles.length == 2 && "001 初见".equals(numOn.titles[0]));

        System.out.println("=== 自定义分章正则与校验 ===");
        check("空正则被拒绝", NovelChapterRules.validatePattern("") != null);
        check("匹配空行的正则被拒绝", NovelChapterRules.validatePattern("^.*$") != null);
        check("非法语法正则被拒绝", NovelChapterRules.validatePattern("^[[[") != null);
        check("合法自定义正则通过校验", NovelChapterRules.validatePattern("^【.+】$") == null);

        NovelChapterRules.Config customCfg = new NovelChapterRules.Config(false, false, false,
                Collections.singletonList(new NovelChapterRules.Rule("方括号", "^【.+】$", true)));
        String customBook = "【引】\n甲\n【破】\n乙";
        TxtNovelSource.Split customSplit = TxtNovelSource.splitChapters(customBook, new NovelChapterRules.Compiled(customCfg));
        check("自定义正则准确切出 2 章", customSplit.titles.length == 2 && "【引】".equals(customSplit.titles[0]));

        System.out.println("=== 序列化往返与模板 ===");
        String raw = NovelChapterRules.serialize(customCfg);
        NovelChapterRules.Config parsed = NovelChapterRules.parse(raw);
        check("序列化往返保留标志与规则",
                !parsed.englishChapters && !parsed.chineseSpecialHeads && !parsed.numericHeads
                        && parsed.rules.size() == 1 && "方括号".equals(parsed.rules.get(0).name)
                        && "^【.+】$".equals(parsed.rules.get(0).pattern));
        check("默认配置序列化为空字符串", NovelChapterRules.serialize(new NovelChapterRules.Config()).isEmpty());
        List<NovelChapterRules.Rule> templates = NovelChapterRules.builtinTemplates();
        boolean allTemplatesValid = !templates.isEmpty();
        for (NovelChapterRules.Rule r : templates) {
            if (NovelChapterRules.validatePattern(r.pattern) != null) allTemplatesValid = false;
        }
        check("所有内置分章模板均通过正则校验", allTemplatesValid);

        System.out.println();
        System.out.println("通过 " + pass + " / " + (pass + fail));
        if (fail > 0) System.exit(1);
    }
}
