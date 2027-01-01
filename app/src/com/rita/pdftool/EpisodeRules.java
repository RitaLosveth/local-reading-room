package com.rita.pdftool;

/** The player owns seeks and completion. These decisions are pure and use milliseconds. */
final class EpisodeRules {
    static boolean fits(int duration, int head, int tail) {
        return head >= 0 && tail >= 0 && duration >= 30000L + head + tail;
    }
    static int action(int duration, int position, int head, int tail, boolean first,
                      boolean manualTail, int a, int b) {
        if (a >= 0 && b > a && b <= duration) return position >= b ? a : -1;
        if (!fits(duration, head, tail)) return -1;
        if (first && head > 0 && position < head) return head;
        if (!manualTail && tail > 0 && position >= duration - tail) return duration;
        return -1;
    }
    static int seconds(String text) {
        if (text.trim().isEmpty()) return 0;
        try {
            int value = Integer.parseInt(text.trim());
            return value < 0 || value > 3600 ? -1 : value;
        } catch (NumberFormatException e) { return -1; }
    }
}
