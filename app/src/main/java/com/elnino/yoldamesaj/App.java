package com.elnino.yoldamesaj;

import android.app.Application;
import android.content.Context;

import java.io.PrintWriter;
import java.io.StringWriter;

/** Uygulama çökerse hatayı "Son olaylar"a yazar. */
public class App extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        final Context c = getApplicationContext();
        final Thread.UncaughtExceptionHandler old = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread t, Throwable e) {
                try {
                    StringWriter sw = new StringWriter();
                    e.printStackTrace(new PrintWriter(sw));
                    String[] lines = sw.toString().split("\n");
                    StringBuilder b = new StringBuilder("ÇÖKTÜ: ");
                    int n = 0;
                    for (String l : lines) {
                        String x = l.trim();
                        if (n == 0 || x.contains("yoldamesaj") || x.startsWith("Caused by")) {
                            b.append(x.replace("com.elnino.yoldamesaj.", "")).append(" | ");
                            if (++n >= 6) break;
                        }
                    }
                    Prefs.logNow(c, b.toString());
                } catch (Throwable ignored) { }
                if (old != null) old.uncaughtException(t, e);
            }
        });
    }
}
