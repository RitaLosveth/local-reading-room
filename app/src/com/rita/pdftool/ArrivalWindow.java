package com.rita.pdftool;

import java.util.Calendar;

final class ArrivalWindow {
    static long cutoff(long now, int days) {
        Calendar day = Calendar.getInstance();
        day.setTimeInMillis(now);
        day.set(Calendar.HOUR_OF_DAY, 0);
        day.set(Calendar.MINUTE, 0);
        day.set(Calendar.SECOND, 0);
        day.set(Calendar.MILLISECOND, 0);
        day.add(Calendar.DAY_OF_MONTH, 1 - Math.max(1, days));
        return day.getTimeInMillis();
    }
    static long first(Long known, boolean initialized, long scan) {
        return known == null ? (initialized ? scan : 0L) : known;
    }
}
