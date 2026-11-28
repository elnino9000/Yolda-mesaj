package com.elnino.yoldamesaj;

import android.accessibilityservice.AccessibilityService;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioManager;
import android.media.VolumeProvider;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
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
 * Ekran açıkken: erişilebilirlik tuş olayları ile ses kısma tuşuna iki kez basma yakalanır.
 * Ekran kapalıyken: erişilebilirlik tuşları gelmez. Bu yüzden ekran kapanınca bir "ses kontrolü"
 * oturumu açılır; Android ekran kapalıyken ses tuşlarını bu oturuma yollar. Ekran açılınca
 * oturum kapatılır, ses tuşları normale döner.
 *
 * Tek basışlar kaybolmaz: kısa bir bekleme sonrası sesi normal şekilde kısar/açar.
 */
public class KeyService extends AccessibilityService {

    static final long DOUBLE_MS = 450;
    static volatile KeyService instance;

    private final Handler h = new Handler(Looper.getMainLooper());
    private AudioManager audio;
    private MediaSession session;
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

    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            if (Intent.ACTION_SCREEN_OFF.equals(i.getAction())) {
                Prefs.log(KeyService.this, "Ekran kapandı");
                startScreenOffListening();
            } else {
                stopScreenOffListening();
            }
        }
    };

    @Override
    protected void onServiceConnected() {
        instance = this;
        audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_USER_PRESENT);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(screenReceiver, f, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(screenReceiver, f);
        }
        Prefs.log(this, "Servis çalışıyor");
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (pm != null && !pm.isInteractive()) startScreenOffListening();
    }

    @Override
    public void onDestroy() {
        instance = null;
        try { unregisterReceiver(screenReceiver); } catch (Exception ignored) { }
        stopScreenOffListening();
        super.onDestroy();
    }

    @Override
    public boolean onUnbind(Intent intent) {
        instance = null;
        stopScreenOffListening();
        return super.onUnbind(intent);
    }

    // ---------------- Ekran açıkken ----------------

    @Override
    protected boolean onKeyEvent(KeyEvent e) {
        if (e.getKeyCode() != KeyEvent.KEYCODE_VOLUME_DOWN) return false;
        if (!Prefs.enabled(this)) return false;
        if (SendActivity.visible) return false; // mesaj ekranı açıkken tuş normal çalışsın

        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            if (e.getRepeatCount() == 0) Prefs.log(this, "Ses kısma tuşu (ekran açık)");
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
            Prefs.log(this, "Ekran açıkken iki kez basıldı");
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
            audio.adjustSuggestedStreamVolume(AudioManager.ADJUST_LOWER,
                    AudioManager.USE_DEFAULT_STREAM_TYPE, AudioManager.FLAG_SHOW_UI);
        } catch (Exception ignored) { }
    }

    // ---------------- Ekran kapalıyken ----------------

    private void startScreenOffListening() {
        if (!Prefs.enabled(this) || !Prefs.screenOff(this)) return;
        if (session != null) return;
        try {
            session = new MediaSession(this, "YoldaMesaj");
            session.setPlaybackState(new PlaybackState.Builder()
                    .setState(PlaybackState.STATE_PLAYING, 0, 0f)
                    .build());
            session.setPlaybackToRemote(new VolumeProvider(
                    VolumeProvider.VOLUME_CONTROL_RELATIVE, 100, 50) {
                @Override
                public void onAdjustVolume(int direction) {
                    onScreenOffVolume(direction);
                }
            });
            session.setActive(true);
            Prefs.log(this, "Ekran kapalı dinleme açıldı");
        } catch (Exception ex) {
            session = null;
            Prefs.log(this, "Ekran kapalı dinleme AÇILAMADI: " + ex.getMessage());
        }
    }

    private void stopScreenOffListening() {
        h.removeCallbacks(offSingle);
        offWaiting = false;
        if (session == null) return;
        try {
            session.setActive(false);
            session.release();
        } catch (Exception ignored) { }
        session = null;
    }

    private long offLast = 0;
    private boolean offWaiting = false;
    private final Runnable offSingle = new Runnable() {
        @Override
        public void run() {
            offWaiting = false;
            adjustMusic(AudioManager.ADJUST_LOWER);
        }
    };

    private void onScreenOffVolume(int direction) {
        Prefs.log(this, "Ekran kapalıyken ses tuşu geldi (" + (direction < 0 ? "kısma" : direction > 0 ? "açma" : "?") + ")");
        if (direction > 0) {
            adjustMusic(AudioManager.ADJUST_RAISE);
            return;
        }
        if (direction == 0) return;
        long now = SystemClock.uptimeMillis();
        if (offWaiting && now - offLast <= DOUBLE_MS) {
            h.removeCallbacks(offSingle);
            offWaiting = false;
            offLast = 0;
            trigger();
        } else {
            offLast = now;
            offWaiting = true;
            h.removeCallbacks(offSingle);
            h.postDelayed(offSingle, DOUBLE_MS);
        }
    }

    private void adjustMusic(int dir) {
        if (audio == null) return;
        try {
            audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, 0);
        } catch (Exception ignored) { }
    }

    // ---------------- Tetikleme ----------------

    private void trigger() {
        Intent i = new Intent(this, SendActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        i.putExtra(SendActivity.EXTRA_FRESH, SystemClock.uptimeMillis());

        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        boolean screenOff = pm != null && !pm.isInteractive();
        // ekranı uyandır
        if (screenOff) {
            try {
                @SuppressWarnings("deprecation")
                PowerManager.WakeLock wl = pm.newWakeLock(PowerManager.FULL_WAKE_LOCK
                        | PowerManager.ACQUIRE_CAUSES_WAKEUP | PowerManager.ON_AFTER_RELEASE, "YoldaMesaj:uyan");
                wl.acquire(4000);
            } catch (Exception e) {
                Prefs.log(this, "Ekran uyandırılamadı: " + e.getMessage());
            }
        }
        try {
            startActivity(i);
            Prefs.log(this, "Mesaj ekranı açılıyor");
        } catch (Exception e) {
            Prefs.log(this, "Mesaj ekranı açılamadı: " + e.getMessage());
        }
        // yedek yol: kilit ekranında tam ekran bildirim
        if (screenOff) postFullScreen(i);
    }

    static final int NOTIF_ID = 77;

    private void postFullScreen(Intent i) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel("tetik", "Mesaj ekranı",
                        NotificationManager.IMPORTANCE_HIGH);
                ch.setSound(null, null);
                ch.enableVibration(false);
                nm.createNotificationChannel(ch);
            }
            PendingIntent pi = PendingIntent.getActivity(this, 1, i,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, "tetik") : new Notification.Builder(this);
            b.setSmallIcon(android.R.drawable.ic_btn_speak_now)
                    .setContentTitle("Yolda Mesaj")
                    .setContentText("Kime mesaj gönderelim?")
                    .setCategory(Notification.CATEGORY_CALL)
                    .setPriority(Notification.PRIORITY_MAX)
                    .setAutoCancel(true)
                    .setTimeoutAfter(30000)
                    .setContentIntent(pi)
                    .setFullScreenIntent(pi, true);
            nm.notify(NOTIF_ID, b.build());
        } catch (Exception e) {
            Prefs.log(this, "Bildirim yolu çalışmadı: " + e.getMessage());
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
