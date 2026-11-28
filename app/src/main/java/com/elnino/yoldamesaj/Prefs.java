package com.elnino.yoldamesaj;

import android.content.Context;
import android.content.SharedPreferences;

final class Prefs {
    private Prefs() { }

    private static SharedPreferences p(Context c) {
        return c.getSharedPreferences("ayarlar", Context.MODE_PRIVATE);
    }

    static boolean enabled(Context c) { return p(c).getBoolean("acik", true); }
    static void setEnabled(Context c, boolean v) { p(c).edit().putBoolean("acik", v).apply(); }

    static boolean screenOff(Context c) { return p(c).getBoolean("ekran_kapali", true); }
    static void setScreenOff(Context c, boolean v) { p(c).edit().putBoolean("ekran_kapali", v).apply(); }

    static boolean autoListenMessage(Context c) { return p(c).getBoolean("oto_dinle", true); }
    static void setAutoListenMessage(Context c, boolean v) { p(c).edit().putBoolean("oto_dinle", v).apply(); }

    /** Çalışan konuşma tanıyıcıyı hatırla. */
    static String goodRecognizer(Context c) { return p(c).getString("tanici", null); }
    static void setGoodRecognizer(Context c, String v) { p(c).edit().putString("tanici", v).apply(); }
}
