package com.rita.pdftool;

import java.util.ArrayList;
import java.util.List;

/** Preserve the actual display order, including mixed folders, natural numbers and time sorts. */
final class ShelfSections {
    final List<String> labels = new ArrayList<>();
    private final List<Integer> offsets = new ArrayList<>();

    void add(int position, String name) {
        int first = name == null || name.isEmpty() ? 0 : name.codePointAt(0);
        String label = Character.isLetter(first) ? new String(Character.toChars(Character.toUpperCase(first)))
                : Character.isDigit(first) ? "0–9" : "#";
        if (!labels.isEmpty() && label.equals(labels.get(labels.size()-1))) return;
        labels.add(label);
        offsets.add(position);
    }
    int position(int section) {
        return offsets.isEmpty() ? 0 : offsets.get(Math.max(0, Math.min(offsets.size()-1, section)));
    }
    int section(int position) {
        int i = java.util.Collections.binarySearch(offsets, position);
        return i >= 0 ? i : Math.max(0, -i-2);
    }
}
