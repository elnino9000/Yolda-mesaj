package com.elnino.yoldamesaj;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

/** iOS tarzı koyu tema yardımcıları: kalın, iri yazı ve parlak renkler. */
final class Ui {
    private Ui() { }

    static final int BG = 0xFF000000;
    static final int CARD = 0xFF1C1C1E;
    static final int CARD2 = 0xFF2C2C2E;
    static final int GRAY = 0xFF98989F;
    static final int GREEN = 0xFF30D158;
    static final int BLUE = 0xFF0A84FF;
    static final int RED = 0xFFFF453A;
    static final int ORANGE = 0xFFFF9F0A;
    static final int PURPLE = 0xFFBF5AF2;

    static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    static TextView text(Context c, String s, float sp, boolean bold, int color) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        return t;
    }

    static GradientDrawable round(int color, float radiusPx) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radiusPx);
        return g;
    }

    static GradientDrawable gradient(int a, int b, float radiusPx) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{a, b});
        g.setCornerRadius(radiusPx);
        return g;
    }

    /** Büyük, parlak, yuvarlak köşeli düğme. */
    static TextView button(Context c, String s, int a, int b) {
        TextView t = text(c, s, 22, true, Color.WHITE);
        t.setGravity(Gravity.CENTER);
        int p = dp(c, 18);
        t.setPadding(p, p, p, p);
        t.setBackground(gradient(a, b, dp(c, 22)));
        t.setClickable(true);
        t.setFocusable(true);
        return t;
    }

    static LinearLayout.LayoutParams lp(int w, int h, int topMarginPx) {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(w, h);
        l.topMargin = topMarginPx;
        return l;
    }
}
