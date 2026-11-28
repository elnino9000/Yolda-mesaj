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

    static boolean screenOff(Context c) { return p(c).getBoolean("ekran_kapali", false); }
    static void setScreenOff(Context c, boolean v) { p(c).edit().putBoolean("ekran_kapali", v).apply(); }

    static boolean autoListenMessage(Context c) { return p(c).getBoolean("oto_dinle", true); }
    static void setAutoListenMessage(Context c, boolean v) { p(c).edit().putBoolean("oto_dinle", v).apply(); }

    /** Son olaylar (sorun bulmak için). */
    static synchronized void log(Context c, String msg) { write(c, msg, false); }
    static synchronized void logNow(Context c, String msg) { write(c, msg, true); }

    private static void write(Context c, String msg, boolean now) {
        String t = new java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US).format(new java.util.Date());
        String old = p(c).getString("kayit", "");
        String all = t + "  " + msg + (old.isEmpty() ? "" : "\n" + old);
        String[] lines = all.split("\n");
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < lines.length && i < 20; i++) { if (i > 0) b.append('\n'); b.append(lines[i]); }
        SharedPreferences.Editor e = p(c).edit().putString("kayit", b.toString());
        if (now) e.commit(); else e.apply();
    }
    static String logText(Context c) { return p(c).getString("kayit", ""); }
    static void clearLog(Context c) { p(c).edit().remove("kayit").apply(); }

    static String geminiKey(Context c) { return p(c).getString("gemini", "").trim(); }
    static void setGeminiKey(Context c, String v) { p(c).edit().putString("gemini", v == null ? "" : v.trim()).apply(); }

    /** Çalışan konuşma tanıyıcıyı hatırla. */
    static String goodRecognizer(Context c) { return p(c).getString("tanici", null); }
    static void setGoodRecognizer(Context c, String v) { p(c).edit().putString("tanici", v).apply(); }
}
