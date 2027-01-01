package com.rita.pdftool;

import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;

/** Insertion order is the user-selected order. The same file can belong to several lists. */
final class CollectionList {
    static final String LATER = "稍后阅读";
    final LinkedHashMap<String,LinkedHashSet<String>> folders = new LinkedHashMap<>();

    boolean create(String title) {
        title = title.trim();
        if (title.isEmpty() || title.length() > 64 || folders.containsKey(title)) return false;
        folders.put(title, new LinkedHashSet<>());
        return true;
    }
    boolean rename(String from, String to) {
        to = to.trim();
        if (!folders.containsKey(from) || to.isEmpty() || to.length() > 64 || folders.containsKey(to)) return false;
        LinkedHashMap<String,LinkedHashSet<String>> result = new LinkedHashMap<>();
        for (Map.Entry<String,LinkedHashSet<String>> e : folders.entrySet())
            result.put(e.getKey().equals(from) ? to : e.getKey(), e.getValue());
        folders.clear();
        folders.putAll(result);
        return true;
    }
    void move(String from, String to, List<String> items, boolean copy) {
        if (to.equals(from) || !folders.containsKey(to)) return;
        folders.get(to).addAll(items);
        if (!copy && from != null && folders.containsKey(from)) folders.get(from).removeAll(items);
    }
    void reorder(String folder, String entry, int target) {
        LinkedHashSet<String> values = folders.get(folder);
        if (values == null || !values.contains(entry)) return;
        List<String> list = new ArrayList<>(values);
        list.remove(entry);
        list.add(Math.max(0, Math.min(list.size(), target)), entry);
        values.clear();
        values.addAll(list);
    }
    void merge(CollectionList imported) {
        for (Map.Entry<String, LinkedHashSet<String>> entry : imported.folders.entrySet()) {
            create(entry.getKey());
            folders.get(entry.getKey()).addAll(entry.getValue());
        }
    }
}
