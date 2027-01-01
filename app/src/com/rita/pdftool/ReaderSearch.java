package com.rita.pdftool;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.BaseAdapter;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

final class ReaderSearch {
    static final int LIMIT = 300;
    private ReaderSearch() { }

    static final class Hit {
        final int chapter, offset;
        final String label;
        Hit(int chapter, int offset, String label) {
            this.chapter = chapter;
            this.offset = offset;
            this.label = label;
        }
    }

    static void ask(Activity host, String title, Consumer<String> search) {
        EditText input = new EditText(host);
        input.setSingleLine();
        input.setHint("输入关键词");
        LinearLayout box = new LinearLayout(host);
        box.setPadding(Ui.dp(host, 22), 0, Ui.dp(host, 22), 0);
        box.addView(input, new LinearLayout.LayoutParams(-1, -2));
        AlertDialog dialog = AppDialogs.builder(host).setTitle(title).setView(box)
                .setPositiveButton("搜索", null).setNegativeButton("取消", null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String query = input.getText().toString().trim();
            if (query.isEmpty()) { input.setError("请输入关键词"); return; }
            dialog.dismiss();
            search.accept(query);
        });
    }

    /** 后台扫描可取消；对话框或文档离开后不再提交过期结果。 */
    static void run(Activity host, String query, Callable<List<Hit>> task, Consumer<Hit> jump) {
        AlertDialog waiting = AppDialogs.builder(host).setTitle("正在搜索")
                .setMessage(query).setNegativeButton("取消", null).show();
        Thread worker = new Thread(() -> {
            List<Hit> found = null;
            try { found = task.call(); }
            catch (Exception ignored) { }
            List<Hit> hits = found;
            if (Thread.currentThread().isInterrupted()) return;
            host.runOnUiThread(() -> {
                if (host.isFinishing() || host.isDestroyed() || !waiting.isShowing()) return;
                waiting.dismiss();
                if (hits == null || hits.isEmpty()) {
                    AppDialogs.builder(host).setTitle(hits == null ? "无法搜索这份文件" : "没有找到匹配文字")
                            .setMessage(hits == null ? "请检查文件是否仍可读取。" : "请尝试其他关键词。扫描图片不会被当成正文搜索。")
                            .setPositiveButton("知道了", null).show();
                    return;
                }
                String[] labels = new String[hits.size()];
                for (int i = 0; i < hits.size(); i++) labels[i] = hits.get(i).label;
                AppDialogs.builder(host).setTitle(hits.size() == LIMIT ? "搜索结果（前 " + LIMIT + " 条）"
                                : "搜索结果（" + hits.size() + " 条）")
                        .setItems(labels, (dialog, index) -> jump.accept(hits.get(index)))
                        .setNegativeButton("关闭", null).show();
            });
        }, "reader-search");
        waiting.setOnDismissListener(d -> worker.interrupt());
        worker.start();
    }

    static List<Hit> novel(NovelSource source, String query) {
        List<Hit> hits = new ArrayList<>();
        java.util.regex.Pattern matcher = java.util.regex.Pattern.compile(java.util.regex.Pattern.quote(query),
                java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.UNICODE_CASE);
        for (int chapter = 0; chapter < source.chapterCount() && hits.size() < LIMIT
                && !Thread.currentThread().isInterrupted(); chapter++) {
            String body = source.text(chapter);
            java.util.regex.Matcher matches = matcher.matcher(body);
            while (hits.size() < LIMIT && !Thread.currentThread().isInterrupted() && matches.find()) {
                int start = Math.max(0, matches.start() - 20);
                int end = Math.min(body.length(), matches.end() + 30);
                String excerpt = body.substring(start, end).replaceAll("\\s+", " ");
                hits.add(new Hit(chapter, matches.start(), source.title(chapter) + "\n" + excerpt));
            }
        }
        return hits;
    }

    static void chapters(Activity host, NovelSource source, int current, Consumer<Integer> jump,
                         Runnable toggleOrder) {
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        int gap = Ui.dp(host, 12);
        box.setPadding(Ui.dp(host, 16), gap, Ui.dp(host, 16), 0);
        EditText input = new EditText(host);
        input.setSingleLine();
        input.setHint("搜索章名或章号");
        input.setTextColor(Palette.textMain(host));
        input.setHintTextColor(Palette.textSub(host));
        input.setTextSize(15);
        input.setMinHeight(Ui.dp(host, 48));
        input.setBackground(Palette.isLiquid(host)
                ? LiquidGlass.surface(host, LiquidGlass.Material.FROSTED, 18)
                : Ui.rect(Palette.surface(host), gap));
        input.setPadding(gap, 0, gap, 0);
        box.addView(input, new LinearLayout.LayoutParams(-1, -2));
        ListView list = new ListView(host);
        list.setDividerHeight(0);
        list.setPadding(0, gap / 2, 0, 0);
        box.addView(list, new LinearLayout.LayoutParams(-1, Math.min(Ui.dp(host, 360),
                host.getResources().getDisplayMetrics().heightPixels / 2)));
        TextView empty = Ui.text(host, "没有匹配的章节", 14, Palette.textSub(host));
        empty.setPadding(0, gap, 0, gap);
        box.addView(empty);
        list.setEmptyView(empty);
        List<Integer> indices = new ArrayList<>();
        BaseAdapter adapter = new BaseAdapter() {
            @Override public int getCount() { return indices.size(); }
            @Override public Integer getItem(int i) { return indices.get(i); }
            @Override public long getItemId(int i) { return getItem(i); }
            @Override public View getView(int i, View recycled, ViewGroup parent) {
                TextView row = recycled == null ? Ui.text(host, "", 15, Palette.textMain(host))
                        : (TextView) recycled;
                int chapter = getItem(i);
                boolean selected = chapter == current;
                row.setMinHeight(Ui.dp(host, 50));
                row.setBackground(selected ? Palette.isLiquid(host)
                        ? LiquidGlass.surface(host, LiquidGlass.Material.LENS, 16)
                        : Ui.rect(Palette.tint(host), gap) : null);
                row.setPadding(gap, gap / 2, gap, gap / 2);
                row.setTextColor(selected ? Palette.accent(host) : Palette.textMain(host));
                row.setText((selected ? "当前 · " : "") + source.directoryTitle(chapter));
                return row;
            }
        };
        list.setAdapter(adapter);
        Runnable filter = () -> {
            indices.clear();
            String query = input.getText().toString().trim().toLowerCase(Locale.ROOT);
            int number = query.matches("[0-9０-９]+") ? ChapterOrder.parse(query) : -1;
            for (int i = 0; i < source.chapterCount(); i++) {
                if (number >= 0 ? source.chapterNumber(i) == number
                        : query.isEmpty() || source.directoryTitle(i).toLowerCase(Locale.ROOT).contains(query))
                    indices.add(i);
            }
            // For books with unnumbered headings, retain the familiar jump by position.
            if (!source.hasChapterNumbers() && number > 0 && number <= source.chapterCount()) indices.add(number - 1);
            adapter.notifyDataSetChanged();
            list.setSelection(query.isEmpty() ? current : 0);
        };
        filter.run();
        input.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            public void onTextChanged(CharSequence s, int start, int before, int count) { filter.run(); }
            public void afterTextChanged(Editable s) { }
        });
        box.setFocusableInTouchMode(true);
        box.requestFocus();
        AlertDialog.Builder builder = AppDialogs.builder(host).setTitle("目录 · " + source.chapterCount() + " 章")
                .setView(box).setNegativeButton("关闭", null);
        if (source.canReorder()) builder.setNeutralButton(source.originalOrder() ? "按章号排列" : "按原书顺序",
                (d, which) -> toggleOrder.run());
        AlertDialog dialog = builder.show();
        list.setOnItemClickListener((parent, row, position, id) -> {
            int chapter = indices.get(position);
            dialog.dismiss();
            jump.accept(chapter);
        });
    }
}
