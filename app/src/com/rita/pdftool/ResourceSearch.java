package com.rita.pdftool;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.function.Function;
import java.util.function.ToIntFunction;

/** Immutable search keys for a single, already ordered resource snapshot. */
final class ResourceSearch<T> {
    private final List<T> items;
    private final String[] keys;
    private final String[] titles;
    private final int[] kinds;

    private static final java.util.regex.Pattern SPACES = java.util.regex.Pattern.compile("[\\s\\u3000]+");
    private static final java.util.regex.Pattern TRIM = java.util.regex.Pattern.compile("[\\s\\u3000_\\-()（）【】\\[\\]]+");
    private static final java.util.regex.Pattern ZERO = java.util.regex.Pattern.compile("(?<![0-9])0+(?=[0-9])");

    static String normalize(String value) {
        String key = ChapterOrder.nameKey(value.toLowerCase(Locale.ROOT));
        key = TRIM.matcher(key).replaceAll("");
        return ZERO.matcher(key).replaceAll("");
    }
    static int sizeGroup(long bytes) {
        return bytes < 0 ? 5 : bytes < (10L << 20) ? 1 : bytes < (100L << 20) ? 2 : bytes < (1L << 30) ? 3 : 4;
    }
    static String[] terms(String text) {
        String[] parts = SPACES.split(text.trim());
        for (int i = 0; i < parts.length; i++) {
            String clean = normalize(parts[i]);
            parts[i] = clean.isEmpty() ? parts[i] : clean;
        }
        return parts;
    }
    private static boolean matches(String key, String[] terms) {
        for (String term : terms) if (!key.contains(term)) return false;
        return true;
    }

    ResourceSearch(List<T> ordered, Function<T,String> label, ToIntFunction<T> kind) {
        this(ordered, label, kind, null);
    }

    ResourceSearch(List<T> ordered, Function<T,String> label, ToIntFunction<T> kind, Function<T,String> title) {
        items = new ArrayList<>(ordered);
        titles = title == null ? null : new String[items.size()];
        keys = new String[items.size()];
        kinds = new int[items.size()];
        for (int i = 0; i < items.size(); i++) {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException();
            T item = items.get(i);
            keys[i] = normalize(label.apply(item));
            if (titles != null) titles[i] = normalize(title.apply(item));
            kinds[i] = kind.applyAsInt(item);
        }
    }

    List<T> find(String text, int kind) {
        String[] words = terms(text);
        List<T> byPath = new ArrayList<>();
        List<T> found = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            if ((i & 255) == 0 && Thread.currentThread().isInterrupted()) throw new CancellationException();
            if ((kind < 0 || kind == kinds[i]) && matches(keys[i], words)) {
                if (titles == null || matches(titles[i], words)) found.add(items.get(i));
                else byPath.add(items.get(i));
            }
        }
        found.addAll(byPath);
        return found;
    }
}
