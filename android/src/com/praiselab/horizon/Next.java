package com.praiselab.horizon;

import android.content.SharedPreferences;

import java.util.Calendar;

/** "Next, I will ...": one line where the page dots rest. It goes by itself at four in the morning. */
final class Next {
    static final int MAX = 80;

    private Next() { }

    static String get(SharedPreferences sp) {
        String s = sp.getString("next", "");
        return s.isEmpty() || System.currentTimeMillis() >= sp.getLong("nextEnds", 0) ? "" : s;
    }

    static void set(SharedPreferences sp, String text) {
        String s = text.replaceAll("\\s+", " ").trim();
        if (s.length() > MAX) s = s.substring(0, MAX);
        Calendar k = Calendar.getInstance();
        if (k.get(Calendar.HOUR_OF_DAY) >= 4) k.add(Calendar.DAY_OF_MONTH, 1);
        k.set(Calendar.HOUR_OF_DAY, 4); k.set(Calendar.MINUTE, 0); k.set(Calendar.SECOND, 0); k.set(Calendar.MILLISECOND, 0);
        sp.edit().putString("next", s).putLong("nextEnds", k.getTimeInMillis()).apply();
    }
}
