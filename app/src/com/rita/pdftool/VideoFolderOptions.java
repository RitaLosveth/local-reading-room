package com.rita.pdftool;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.net.Uri;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Toast;

final class VideoFolderOptions {
    final SharedPreferences prefs;
    final String key;
    int head, tail;
    boolean remember;
    VideoFolderOptions(Activity host, Uri parent) {
        prefs = host.getSharedPreferences("video_folder_options", 0);
        key = parent == null ? null : Prefs.keyOf(parent.toString()) + ".";
        read();
    }
    private void read() {
        remember = key != null && prefs.getBoolean(key + "remember", false);
        head = key == null ? 0 : prefs.getInt(key + "head", 0);
        tail = key == null ? 0 : prefs.getInt(key + "tail", 0);
    }
    int get(String name, int fallback) { return remember ? prefs.getInt(key + name, fallback) : fallback; }
    void set(String name, int value) {
        if (remember) prefs.edit().putInt(key + name, value).apply();
    }
    private static EditText field(Activity host, LinearLayout panel, String label, int time) {
        panel.addView(Ui.text(host, label, 14, Palette.textMain(host)));
        EditText input = new EditText(host);
        input.setTextColor(Palette.textMain(host));
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        input.setText(Integer.toString(time / 1000));
        input.setSelectAllOnFocus(true);
        panel.addView(input, new LinearLayout.LayoutParams(-1, -2));
        return input;
    }
    AlertDialog edit(Activity host, int speed, int scale, Runnable changed) {
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(host, 20);
        box.setPadding(pad, pad/2, pad, 0);
        EditText start = field(host, box, "片头秒数", head);
        EditText end = field(host, box, "片尾秒数", tail);
        CheckBox keep = new CheckBox(host);
        keep.setText("本目录单独记忆倍速、画面比例、音轨与字幕");
        keep.setTextColor(Palette.textMain(host));
        keep.setChecked(remember);
        box.addView(keep);
        box.addView(Ui.text(host, "填 0 关闭跳过。剩余正片不足 30 秒时不跳过。片头从下次打开生效，拖回片头或片尾可完整观看。", 13, Palette.textSub(host)));
        ScrollView scroll = new ScrollView(host);
        scroll.addView(box);
        AlertDialog dialog = AppDialogs.builder(host).setTitle("当前目录播放设置").setView(scroll)
                .setNegativeButton("取消", null).setPositiveButton("保存", null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            int h = EpisodeRules.seconds(start.getText().toString()), t = EpisodeRules.seconds(end.getText().toString());
            if (h < 0 || t < 0) {
                (h < 0 ? start : end).setError("请输入 0 到 3600 秒");
                return;
            }
            SharedPreferences.Editor e = prefs.edit().putInt(key + "head", h * 1000)
                    .putInt(key + "tail", t * 1000).putBoolean(key + "remember", keep.isChecked());
            if (keep.isChecked()) e.putInt(key + "speed", speed).putInt(key + "scale", scale);
            else for (String name : new String[]{"speed", "scale", "audio", "subtitle"}) e.remove(key + name);
            e.apply();
            read();
            changed.run();
            dialog.dismiss();
            Toast.makeText(host, "已保存当前目录设置", Toast.LENGTH_SHORT).show();
        });
        return dialog;
    }
}
