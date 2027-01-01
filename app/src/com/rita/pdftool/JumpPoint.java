package com.rita.pdftool;

import java.util.ArrayList;
import java.util.List;

final class JumpPoint {
    final int index, raw, character, illustration;
    final float fraction;
    final boolean done;

    JumpPoint(int index, float fraction, boolean done) { this(index, fraction, done, -1, -1, -1); }
    JumpPoint(int index, float fraction, boolean done, int raw, int character, int illustration) {
        this.index = index;
        this.fraction = fraction;
        this.done = done;
        this.raw = raw;
        this.character = character;
        this.illustration = illustration;
    }
    private String encode() {
        return index + "," + fraction + "," + done + "," + raw + "," + character + "," + illustration;
    }
    static String prepend(String previous, JumpPoint point) {
        String first = point.encode();
        StringBuilder result = new StringBuilder(first);
        int count = 1;
        for (JumpPoint old : list(previous)) {
            String value = old.encode();
            if (first.equals(value)) continue;
            result.append(';').append(value);
            if (++count == 5) break;
        }
        return result.toString();
    }
    static List<JumpPoint> list(String value) {
        List<JumpPoint> result = new ArrayList<>();
        for (String part : value.split(";")) {
            String[] p = part.split(",");
            if (p.length != 6) continue;
            try {
                int index = Integer.parseInt(p[0]);
                float fraction = Float.parseFloat(p[1]);
                if (index < 0 || !(fraction >= 0 && fraction <= 1)) continue;
                result.add(new JumpPoint(index, fraction, Boolean.parseBoolean(p[2]),
                        Integer.parseInt(p[3]), Integer.parseInt(p[4]), Integer.parseInt(p[5])));
                if (result.size() == 5) break;
            } catch (NumberFormatException ignored) { }
        }
        return result;
    }
}
