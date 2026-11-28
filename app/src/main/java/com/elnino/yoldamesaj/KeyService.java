package com.elnino.yoldamesaj;

import android.accessibilityservice.AccessibilityService;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.List;

/**
 * Arka planda bekleyen servis. Pil harcamaz: mikrofonu açmaz, sadece tuş olaylarını bekler.
 *
 * Ekran açıkken ses kısma tuşuna iki kez basılınca mesaj ekranını açar.
 *  1) Erişilebilirlik tuş olayları ile (tuş normal işini yapmaz, tek basışta ses yine kısılır)
 *  2) Yedek: ses seviyesinin arka arkaya iki kez düşmesi ile
 * Mesaj onaylanınca WhatsApp'ta Gönder'e basar.
 */
public class KeyService extends AccessibilityService {

    static final long DOUBLE_MS = 450;
    static volatile KeyService instance;

    private final Handler h = new Handler(Looper.getMainLooper());
    private AudioManager audio;
    private long lastDown = 0;
    private boolean waitingSingle = false;

    // WhatsApp'ta Gönder'e basma isteği
    static volatile long sendRequestAt = 0;
    private int sendTries = 0;

    private final Runnable singlePress = new Runnable() {
        @Override
        public void run() {
            waitingSingle = false;
            lowerVolumeNormally();
        }
    };

    @Override
    protected void onServiceConnected() {
        instance = this;
        audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        registerVolumeWatch();
        Prefs.log(this, "Servis çalışıyor");
    }

    @Override
    public void onDestroy() {
        instance = null;
        try { if (volReceiverOn) unregisterReceiver(volReceiver); } catch (Exception ignored) { }
        volReceiverOn = false;
        super.onDestroy();
    }

    @Override
    public boolean onUnbind(Intent intent) {
        instance = null;
        return super.onUnbind(intent);
    }

    // ---------------- Yol 1: tuş olayları ----------------

    @Override
    protected boolean onKeyEvent(KeyEvent e) {
        if (e.getKeyCode() != KeyEvent.KEYCODE_VOLUME_DOWN) return false;
        if (!Prefs.enabled(this)) return false;
        if (SendActivity.visible) return false; // mesaj ekranı açıkken tuş normal çalışsın

        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            if (e.getRepeatCount() > 0) {
                // basılı tutuluyor: normal ses kısma
                h.removeCallbacks(singlePress);
                waitingSingle = false;
                lowerVolumeNormally();
                return true;
            }
            onVolumeDownPress();
        }
        return true; // hem basma hem bırakma bizde
    }

    private void onVolumeDownPress() {
        long now = SystemClock.uptimeMillis();
        if (waitingSingle && now - lastDown <= DOUBLE_MS) {
            h.removeCallbacks(singlePress);
            waitingSingle = false;
            lastDown = 0;
            Prefs.log(this, "İki kez basıldı");
            trigger();
        } else {
            lastDown = now;
            waitingSingle = true;
            h.removeCallbacks(singlePress);
            h.postDelayed(singlePress, DOUBLE_MS);
        }
    }

    private void lowerVolumeNormally() {
        if (audio == null) return;
        try {
            ignoreVolUntil = SystemClock.uptimeMillis() + 400;
            audio.adjustSuggestedStreamVolume(AudioManager.ADJUST_LOWER,
                    AudioManager.USE_DEFAULT_STREAM_TYPE, AudioManager.FLAG_SHOW_UI);
        } catch (Exception ignored) { }
    }

    // ---------------- Yol 2 (yedek): ses seviyesi düşüşü ----------------

    private boolean volReceiverOn = false;
    private long ignoreVolUntil = 0;
    private long lastVolEvent = 0;
    private long volLast = 0;
    private int volBefore = -1;

    private final BroadcastReceiver volReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            int type = i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1);
            int now = i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", -1);
            int prev = i.getIntExtra("android.media.EXTRA_PREV_VOLUME_STREAM_VALUE", -1);
            if (SystemClock.uptimeMillis() < ignoreVolUntil) return;
            if (now < 0 || prev < 0 || now >= prev) return;
            if (!Prefs.enabled(KeyService.this) || SendActivity.visible) return;
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm == null || !pm.isInteractive()) return; // sadece ekran açıkken
            // aynı basış birkaç ses kanalında birden bildirilir: sadece birini say
            long t = SystemClock.uptimeMillis();
            if (t - lastVolEvent < 150) return;
            lastVolEvent = t;
            if (volLast != 0 && t - volLast <= 900) {
                volLast = 0;
                if (volBefore >= 0) {
                    try {
                        ignoreVolUntil = SystemClock.uptimeMillis() + 500;
                        audio.setStreamVolume(type, volBefore, 0); // kısılan sesi geri al
                    } catch (Exception ignored) { }
                }
                volBefore = -1;
                Prefs.log(KeyService.this, "İki kez basıldı (ses seviyesi)");
                trigger();
            } else {
                volLast = t;
                volBefore = prev;
            }
        }
    };

    private void registerVolumeWatch() {
        if (volReceiverOn) return;
        try {
            IntentFilter f = new IntentFilter("android.media.VOLUME_CHANGED_ACTION");
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(volReceiver, f, Context.RECEIVER_EXPORTED);
            else registerReceiver(volReceiver, f);
            volReceiverOn = true;
        } catch (Exception e) {
            Prefs.log(this, "Ses izleme açılamadı: " + e.getMessage());
        }
    }

    // ---------------- Mesaj ekranını aç ----------------

    private void trigger() {
        Intent i = new Intent(this, SendActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        i.putExtra(SendActivity.EXTRA_FRESH, SystemClock.uptimeMillis());
        try {
            startActivity(i);
        } catch (Exception e) {
            Prefs.log(this, "Mesaj ekranı açılamadı: " + e.getMessage());
        }
    }

    // ---------------- WhatsApp'ta Gönder'e basma ----------------

    static void requestSend() {
        sendRequestAt = SystemClock.uptimeMillis();
        KeyService s = instance;
        if (s != null) {
            s.sendTries = 0;
            s.h.postDelayed(s.trySendLoop, 600);
        }
    }

    private final Runnable trySendLoop = new Runnable() {
        @Override
        public void run() {
            if (sendRequestAt == 0) return;
            if (SystemClock.uptimeMillis() - sendRequestAt > 15000) { sendRequestAt = 0; return; }
            if (clickSend()) return;
            if (++sendTries < 25) h.postDelayed(this, 400);
        }
    };

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (sendRequestAt == 0) return;
        clickSend();
    }

    private boolean clickSend() {
        if (sendRequestAt == 0) return false;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return false;
        CharSequence pkg = root.getPackageName();
        if (pkg == null || !pkg.toString().startsWith("com.whatsapp")) return false;
        AccessibilityNodeInfo btn = findSend(root, pkg.toString());
        if (btn == null) return false;
        boolean ok = btn.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        if (ok) {
            sendRequestAt = 0;
            h.postDelayed(new Runnable() {
                @Override
                public void run() {
                    performGlobalAction(GLOBAL_ACTION_BACK);
                }
            }, 900);
        }
        return ok;
    }

    private AccessibilityNodeInfo findSend(AccessibilityNodeInfo root, String pkg) {
        List<AccessibilityNodeInfo> l = root.findAccessibilityNodeInfosByViewId(pkg + ":id/send");
        if (l != null) {
            for (AccessibilityNodeInfo n : l) if (n.isVisibleToUser()) return clickable(n);
        }
        // yedek: açıklaması "Gönder"/"Send" olan düğme
        String[] names = {"Gönder", "Send"};
        for (String nm : names) {
            List<AccessibilityNodeInfo> t = root.findAccessibilityNodeInfosByText(nm);
            if (t == null) continue;
            for (AccessibilityNodeInfo n : t) {
                CharSequence d = n.getContentDescription();
                if (d != null && d.toString().equalsIgnoreCase(nm) && n.isVisibleToUser()) {
                    return clickable(n);
                }
            }
        }
        return null;
    }

    private AccessibilityNodeInfo clickable(AccessibilityNodeInfo n) {
        AccessibilityNodeInfo c = n;
        for (int i = 0; i < 4 && c != null; i++) {
            if (c.isClickable()) return c;
            c = c.getParent();
        }
        return n;
    }

    @Override
    public void onInterrupt() { }
}
