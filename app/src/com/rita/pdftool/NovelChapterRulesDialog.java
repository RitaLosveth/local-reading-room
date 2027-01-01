package com.rita.pdftool;

import android.app.AlertDialog;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.util.List;

/**
 * TXT 小说分章识别与自定义分章正则规则管理弹窗。
 *
 * <p>仅影响 TXT 分章目录解析，绝不修改磁盘原文件；配置持久化在 {@link Prefs}。
 */
final class NovelChapterRulesDialog {

    private final NovelActivity host;
    private final String sampleRaw;
    private final Runnable onChanged;

    NovelChapterRulesDialog(NovelActivity host, String sampleRaw, Runnable onChanged) {
        this.host = host;
        this.sampleRaw = sampleRaw == null ? "" : sampleRaw;
        this.onChanged = onChanged;
    }

    void show() {
        NovelChapterRules.Config cfg = NovelChapterRules.parse(Prefs.getNovelTxtChapterRules());
        openMainDialog(cfg);
    }

    private void openMainDialog(NovelChapterRules.Config cfg) {
        int pad = Ui.dp(host, 16);
        ScrollView scroll = new ScrollView(host);
        LinearLayout root = new LinearLayout(host);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, Ui.dp(host, 8), pad, Ui.dp(host, 8));
        scroll.addView(root, new ViewGroup.LayoutParams(-1, -2));

        TextView hint = Ui.text(host, "默认保留中文「第…章/节/回/篇/集」精准分章。修改规则后将按新规则重新识别当前 TXT 目录，不改动原文件。",
                12.5f, Palette.textSub(host));
        root.addView(hint, lpBottom(Ui.dp(host, 10)));

        Switch swEn = addSwitchRow(root, "识别英文分章（Chapter / Prologue 等）", cfg.englishChapters);
        Switch swZhSpecial = addSwitchRow(root, "识别中文序幕/尾声/番外抬头", cfg.chineseSpecialHeads);
        Switch swNum = addSwitchRow(root, "识别纯数字序号章名（001 / 12. 标题）", cfg.numericHeads);

        TextView secTitle = Ui.title(host, "自定义分章正则（" + cfg.rules.size() + " / " + NovelChapterRules.MAX_RULES + "）", 14);
        LinearLayout.LayoutParams secLp = new LinearLayout.LayoutParams(-1, -2);
        secLp.topMargin = Ui.dp(host, 12);
        secLp.bottomMargin = Ui.dp(host, 6);
        root.addView(secTitle, secLp);

        LinearLayout listBox = new LinearLayout(host);
        listBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(listBox, new LinearLayout.LayoutParams(-1, -2));

        TextView previewTitle = Ui.title(host, "当前书前段分章预览", 13.5f);
        LinearLayout.LayoutParams pvLp = new LinearLayout.LayoutParams(-1, -2);
        pvLp.topMargin = Ui.dp(host, 12);
        pvLp.bottomMargin = Ui.dp(host, 4);
        root.addView(previewTitle, pvLp);

        TextView previewBox = Ui.text(host, "", 12, Palette.textSub(host));
        previewBox.setPadding(Ui.dp(host, 10), Ui.dp(host, 8), Ui.dp(host, 10), Ui.dp(host, 8));
        previewBox.setBackground(Ui.rect(Palette.cardBg(host), Ui.dp(host, 10)));
        root.addView(previewBox, new LinearLayout.LayoutParams(-1, -2));

        final boolean[] dirty = {false};
        final AlertDialog[] holder = {null};

        Runnable updatePreview = () -> {
            cfg.englishChapters = swEn.isChecked();
            cfg.chineseSpecialHeads = swZhSpecial.isChecked();
            cfg.numericHeads = swNum.isChecked();
            if (sampleRaw.isEmpty()) {
                previewBox.setText("当前无可预览正文");
                return;
            }
            TxtNovelSource.Split split = TxtNovelSource.splitChapters(sampleRaw, new NovelChapterRules.Compiled(cfg));
            StringBuilder sb = new StringBuilder();
            sb.append("样本内共切出 ").append(split.titles.length).append(" 章：");
            ChapterOrder order = new ChapterOrder(split.titles, split.volumeHeads);
            int show = Math.min(split.titles.length, 8);
            for (int i = 0; i < show; i++) {
                sb.append('\n').append(split.titles[order.fileIndex(i)]);
            }
            if (split.titles.length > show) sb.append("\n…");
            previewBox.setText(sb.toString());
        };

        Runnable persist = () -> {
            cfg.englishChapters = swEn.isChecked();
            cfg.chineseSpecialHeads = swZhSpecial.isChecked();
            cfg.numericHeads = swNum.isChecked();
            Prefs.setNovelTxtChapterRules(NovelChapterRules.serialize(cfg));
            dirty[0] = true;
            updatePreview.run();
        };

        swEn.setOnCheckedChangeListener((b, v) -> persist.run());
        swZhSpecial.setOnCheckedChangeListener((b, v) -> persist.run());
        swNum.setOnCheckedChangeListener((b, v) -> persist.run());

        Runnable rebuildList = new Runnable() {
            @Override public void run() {
                secTitle.setText("自定义分章正则（" + cfg.rules.size() + " / " + NovelChapterRules.MAX_RULES + "）");
                listBox.removeAllViews();
                if (cfg.rules.isEmpty()) {
                    TextView empty = Ui.text(host, "暂无自定义分章正则，可点下方「新增正则」或「常用模板」。", 13, Palette.textSub(host));
                    empty.setPadding(0, Ui.dp(host, 6), 0, Ui.dp(host, 6));
                    listBox.addView(empty);
                } else {
                    for (int i = 0; i < cfg.rules.size(); i++) {
                        final int idx = i;
                        NovelChapterRules.Rule r = cfg.rules.get(i);
                        LinearLayout row = new LinearLayout(host);
                        row.setOrientation(LinearLayout.HORIZONTAL);
                        row.setGravity(Gravity.CENTER_VERTICAL);
                        row.setPadding(Ui.dp(host, 10), Ui.dp(host, 8), Ui.dp(host, 10), Ui.dp(host, 8));
                        row.setBackground(Ui.touch(host, Palette.cardBg(host), Palette.press(host), 10));

                        LinearLayout info = new LinearLayout(host);
                        info.setOrientation(LinearLayout.VERTICAL);
                        String status = r.enabled ? "已启用" : "已停用";
                        TextView nameTv = Ui.title(host, r.displayName() + "  [" + status + "]", 13.5f);
                        TextView subTv = Ui.text(host, r.pattern, 12, Palette.textSub(host));
                        subTv.setMaxLines(2);
                        info.addView(nameTv);
                        info.addView(subTv);
                        row.addView(info, new LinearLayout.LayoutParams(0, -2, 1f));

                        row.setOnClickListener(v -> {
                            cfg.rules.set(idx, r.withEnabled(!r.enabled));
                            persist.run();
                            this.run();
                        });
                        row.setOnLongClickListener(v -> {
                            AppDialogs.builder(host).setTitle(r.displayName())
                                    .setItems(new String[]{r.enabled ? "停用规则" : "启用规则", "编辑规则", "删除规则"}, (d, which) -> {
                                        if (which == 0) {
                                            cfg.rules.set(idx, r.withEnabled(!r.enabled));
                                            persist.run();
                                            this.run();
                                        } else if (which == 1) {
                                            if (holder[0] != null) holder[0].dismiss();
                                            openRuleEditor(cfg, idx, dirty);
                                        } else {
                                            cfg.rules.remove(idx);
                                            persist.run();
                                            this.run();
                                        }
                                    }).setNegativeButton("取消", null).show();
                            return true;
                        });
                        listBox.addView(row, lpBottom(Ui.dp(host, 6)));
                    }
                }
                updatePreview.run();
            }
        };
        rebuildList.run();

        holder[0] = AppDialogs.builder(host)
                .setTitle("TXT 分章规则")
                .setView(scroll)
                .setPositiveButton("应用并重分", (d, w) -> {
                    persist.run();
                    if (onChanged != null) onChanged.run();
                })
                .setNeutralButton("新增正则", (d, w) -> {
                    if (cfg.rules.size() >= NovelChapterRules.MAX_RULES) {
                        host.toast("最多添加 " + NovelChapterRules.MAX_RULES + " 条自定义分章规则");
                        openMainDialog(cfg);
                        return;
                    }
                    openRuleEditor(cfg, -1, dirty);
                })
                .setNegativeButton("常用模板", (d, w) -> openTemplatesDialog(cfg, dirty))
                .setOnCancelListener(d -> {
                    if (dirty[0] && onChanged != null) onChanged.run();
                })
                .show();
    }

    private void openTemplatesDialog(NovelChapterRules.Config cfg, boolean[] dirty) {
        List<NovelChapterRules.Rule> presets = NovelChapterRules.builtinTemplates();
        String[] labels = new String[presets.size()];
        for (int i = 0; i < presets.size(); i++) labels[i] = presets.get(i).name;
        AppDialogs.builder(host)
                .setTitle("添加常用分章模板")
                .setItems(labels, (d, which) -> {
                    NovelChapterRules.Rule picked = presets.get(which);
                    boolean exists = false;
                    for (NovelChapterRules.Rule r : cfg.rules) {
                        if (r.pattern.equals(picked.pattern)) { exists = true; break; }
                    }
                    if (exists) {
                        host.toast("该模板已在规则列表中");
                    } else if (cfg.rules.size() >= NovelChapterRules.MAX_RULES) {
                        host.toast("已达到自定义规则上限");
                    } else {
                        cfg.rules.add(picked);
                        Prefs.setNovelTxtChapterRules(NovelChapterRules.serialize(cfg));
                        dirty[0] = true;
                        host.toast("已添加「" + picked.name + "」");
                    }
                    openMainDialog(cfg);
                })
                .setNegativeButton("返回", (d, w) -> openMainDialog(cfg))
                .setOnCancelListener(d -> openMainDialog(cfg))
                .show();
    }

    private void openRuleEditor(NovelChapterRules.Config cfg, int editIndex, boolean[] dirty) {
        NovelChapterRules.Rule editing = editIndex >= 0 ? cfg.rules.get(editIndex) : null;
        int pad = Ui.dp(host, 16);
        ScrollView scroll = new ScrollView(host);
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, Ui.dp(host, 8), pad, Ui.dp(host, 8));
        scroll.addView(box, new ViewGroup.LayoutParams(-1, -2));

        EditText nameInput = makeInput("规则名称（选填，如：方括号章节）", editing == null ? "" : editing.name);
        EditText patternInput = makeInput("整行匹配正则表达式（必填，如 ^【.+】$）", editing == null ? "" : editing.pattern);
        box.addView(nameInput, lpBottom(Ui.dp(host, 8)));
        box.addView(patternInput, lpBottom(Ui.dp(host, 8)));

        TextView errorTv = Ui.text(host, "", 12, 0xFFD9534F);
        errorTv.setVisibility(android.view.View.GONE);
        box.addView(errorTv, lpBottom(Ui.dp(host, 6)));

        TextView previewTv = Ui.text(host, "", 12, Palette.textSub(host));
        previewTv.setPadding(Ui.dp(host, 10), Ui.dp(host, 8), Ui.dp(host, 10), Ui.dp(host, 8));
        previewTv.setBackground(Ui.rect(Palette.cardBg(host), Ui.dp(host, 10)));
        box.addView(previewTv, new LinearLayout.LayoutParams(-1, -2));

        Runnable refresh = () -> {
            String pat = patternInput.getText().toString().trim();
            String err = NovelChapterRules.validatePattern(pat);
            if (err != null) {
                errorTv.setText(err);
                errorTv.setVisibility(android.view.View.VISIBLE);
                previewTv.setText("输入合法正则表达式后可实时预览匹配到的章节标题");
                return;
            }
            errorTv.setVisibility(android.view.View.GONE);
            NovelChapterRules.Config probe = new NovelChapterRules.Config(false, false, false,
                    java.util.Collections.singletonList(new NovelChapterRules.Rule("", pat, true)));
            TxtNovelSource.Split split = TxtNovelSource.splitChapters(sampleRaw, new NovelChapterRules.Compiled(probe));
            StringBuilder sb = new StringBuilder();
            sb.append("该正则在样本中切出 ").append(split.titles.length).append(" 段：");
            ChapterOrder order = new ChapterOrder(split.titles, split.volumeHeads);
            int show = Math.min(split.titles.length, 5);
            for (int i = 0; i < show; i++) sb.append('\n').append(split.titles[order.fileIndex(i)]);
            previewTv.setText(sb.toString());
        };
        patternInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { refresh.run(); }
            @Override public void afterTextChanged(Editable s) { }
        });
        refresh.run();

        AlertDialog dialog = AppDialogs.builder(host)
                .setTitle(editIndex >= 0 ? "编辑分章正则" : "新增分章正则")
                .setView(scroll)
                .setPositiveButton("保存", null)
                .setNegativeButton("取消", (d, w) -> openMainDialog(cfg))
                .setOnCancelListener(d -> openMainDialog(cfg))
                .show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String pat = patternInput.getText().toString().trim();
            String err = NovelChapterRules.validatePattern(pat);
            if (err != null) {
                errorTv.setText(err);
                errorTv.setVisibility(android.view.View.VISIBLE);
                return;
            }
            NovelChapterRules.Rule next = new NovelChapterRules.Rule(
                    nameInput.getText().toString(), pat, editing == null || editing.enabled);
            if (editIndex >= 0) cfg.rules.set(editIndex, next);
            else cfg.rules.add(next);
            Prefs.setNovelTxtChapterRules(NovelChapterRules.serialize(cfg));
            dirty[0] = true;
            dialog.dismiss();
            openMainDialog(cfg);
        });
    }

    private Switch addSwitchRow(LinearLayout parent, String label, boolean checked) {
        LinearLayout row = new LinearLayout(host);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, Ui.dp(host, 6), 0, Ui.dp(host, 6));
        TextView tv = Ui.text(host, label, 14, Palette.textMain(host));
        row.addView(tv, new LinearLayout.LayoutParams(0, -2, 1f));
        Switch sw = new Switch(host);
        sw.setChecked(checked);
        row.addView(sw, new LinearLayout.LayoutParams(-2, -2));
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
        return sw;
    }

    private EditText makeInput(String hint, String value) {
        EditText et = new EditText(host);
        et.setHint(hint);
        et.setText(value);
        et.setTextSize(14);
        et.setTextColor(Palette.textMain(host));
        et.setHintTextColor(Palette.textSub(host));
        et.setSingleLine(true);
        return et;
    }

    private static LinearLayout.LayoutParams lpBottom(int bottomPx) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = bottomPx;
        return lp;
    }
}
