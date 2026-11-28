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
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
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
        registerVolumeWatch();
        Prefs.log(this, "Servis çalışıyor");
        SilenceService.start(this);
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (pm != null && !pm.isInteractive()) startScreenOffListening();
    }

    @Override
    public void onDestroy() {
        instance = null;
        try { unregisterReceiver(screenReceiver); } catch (Exception ignored) { }
        try { if (volReceiverOn) unregisterReceiver(volReceiver); } catch (Exception ignored) { }
        volReceiverOn = false;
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
            ignoreVolUntil = SystemClock.uptimeMillis() + 400;
            audio.adjustSuggestedStreamVolume(AudioManager.ADJUST_LOWER,
                    AudioManager.USE_DEFAULT_STREAM_TYPE, AudioManager.FLAG_SHOW_UI);
        } catch (Exception ignored) { }
    }

    // ---------------- Ekran kapalıyken ----------------
    //
    // Xiaomi, ekran kapalıyken ses tuşlarını sadece ses çalan uygulamaya iletiyor.
    // Bu yüzden ekran kapalıyken duyulmayan (tamamen sessiz) bir ses çalınır.
    // Tuş iki yoldan yakalanır:
    //  1) ses kontrol oturumu (onAdjustVolume)
    //  2) müzik sesinin bir kademe azalması (VOLUME_CHANGED)

    private AudioTrack silence;
    private boolean volReceiverOn = false;
    private int raisedFrom = -1;      // ekran kapanınca ses 0 ise kısabilmek için yükseltildi
    private int volBeforePress = -1;  // iki basıştan önceki ses seviyesi
    private long ignoreVolUntil = 0;  // kendi yaptığımız değişiklikleri sayma

    private final BroadcastReceiver volReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            int type = i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1);
            int now = i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", -1);
            int prev = i.getIntExtra("android.media.EXTRA_PREV_VOLUME_STREAM_VALUE", -1);
            if (SystemClock.uptimeMillis() < ignoreVolUntil) return;
            if (now < 0 || prev < 0 || now == prev) return;
            if (!Prefs.enabled(KeyService.this) || SendActivity.visible) return;
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            boolean on = pm != null && pm.isInteractive();
            if (!on && !Prefs.screenOff(KeyService.this)) return;
            Prefs.log(KeyService.this, (on ? "Ekran açık" : "Ekran kapalı") + ": ses (" + streamName(type) + ") "
                    + prev + " → " + now);
            if (now >= prev) return;
            // aynı basış birkaç ses kanalında birden bildirilir: sadece birini say
            long t = SystemClock.uptimeMillis();
            if (t - lastVolEvent < 150) return;
            if (!on && type != AudioManager.STREAM_MUSIC) return;
            lastVolEvent = t;
            onScreenOffMusicDown(type, prev, now);
        }
    };

    private static String streamName(int t) {
        switch (t) {
            case AudioManager.STREAM_MUSIC: return "medya";
            case AudioManager.STREAM_RING: return "zil";
            case AudioManager.STREAM_NOTIFICATION: return "bildirim";
            case AudioManager.STREAM_ALARM: return "alarm";
            case AudioManager.STREAM_VOICE_CALL: return "arama";
            case AudioManager.STREAM_SYSTEM: return "sistem";
            default: return String.valueOf(t);
        }
    }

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

    private void startScreenOffListening() {
        if (!Prefs.enabled(this) || !Prefs.screenOff(this)) return;
        if (session != null) return;
        // 1) sessiz ses
        startSilence();
        // 2) ses 0 ise 1 kademe aç (yoksa kısma tuşu bir şey değiştirmez)
        try {
            int v = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
            raisedFrom = -1;
            if (v < 2) {
                raisedFrom = v;
                ignoreVolUntil = SystemClock.uptimeMillis() + 500;
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, 2, 0);
            }
        } catch (Exception ignored) { }
        // 3) ses değişimi zaten her zaman izleniyor
        registerVolumeWatch();
        // 4) ses kontrol oturumu
        try {
            session = new MediaSession(this, "YoldaMesaj");
            session.setPlaybackState(new PlaybackState.Builder()
                    .setState(PlaybackState.STATE_PLAYING, 0, 1f)
                    .build());
            session.setPlaybackToRemote(new VolumeProvider(
                    VolumeProvider.VOLUME_CONTROL_RELATIVE, 100, 50) {
                @Override
                public void onAdjustVolume(int direction) {
                    onScreenOffVolume(direction);
                }
            });
            session.setActive(true);
            Prefs.log(this, "Ekran kapalı dinleme açıldı" + (silence != null ? " (sessiz ses çalıyor)" : ""));
        } catch (Exception ex) {
            session = null;
            Prefs.log(this, "Ekran kapalı dinleme AÇILAMADI: " + ex.getMessage());
        }
    }

    private void startSilence() {
        if (silence != null) return;
        try {
            int rate = 8000;
            int n = rate / 2; // yarım saniyelik sessizlik, sürekli tekrar
            AudioTrack t = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(rate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build())
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .setBufferSizeInBytes(n * 2)
                    .build();
            t.write(new short[n], 0, n);
            t.setLoopPoints(0, n, -1);
            t.play();
            silence = t;
        } catch (Exception e) {
            silence = null;
            Prefs.log(this, "Sessiz ses başlatılamadı: " + e.getMessage());
        }
    }

    private void stopScreenOffListening() {
        h.removeCallbacks(offSingle);
        offWaiting = false;
        if (silence != null) {
            try { silence.stop(); } catch (Exception ignored) { }
            try { silence.release(); } catch (Exception ignored) { }
            silence = null;
        }
        if (raisedFrom >= 0 && audio != null) {
            try {
                if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 2) {
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, raisedFrom, 0);
                }
            } catch (Exception ignored) { }
            raisedFrom = -1;
        }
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

    /** Yol 1: ses kontrol oturumu tuşu aldı (müzik sesi değişmedi). */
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
            Prefs.log(this, "Ekran kapalıyken iki kez basıldı");
            trigger();
        } else {
            offLast = now;
            offWaiting = true;
            h.removeCallbacks(offSingle);
            h.postDelayed(offSingle, DOUBLE_MS);
        }
    }

    private long musicLast = 0;

    /** Yol 2: müzik sesi bir kademe azaldı. */
    private int musicStep = -1;   // tek basışta sesin kaç kademe düştüğü

    private int pressStream = -1;
    private long lastVolEvent = 0;

    private void onScreenOffMusicDown(int stream, int prev, int cur) {
        pressStream = stream;
        long now = SystemClock.uptimeMillis();
        int drop = prev - cur;
        // telefon iki basışı tek olayda birleştirdiyse: düşüş, tek basışın iki katı
        boolean merged = false;
        if (merged || (musicLast != 0 && now - musicLast <= 900)) {
            if (merged && (musicLast == 0 || now - musicLast > 900)) volBeforePress = prev;
            musicLast = 0;
            // iki basışta kısılan sesi geri al
            if (volBeforePress >= 0) {
                try {
                    ignoreVolUntil = SystemClock.uptimeMillis() + 500;
                    audio.setStreamVolume(stream, volBeforePress, 0);
                } catch (Exception ignored) { }
            }
            volBeforePress = -1;
            Prefs.log(this, "İki kez basıldı (ses seviyesi yolu)");
            trigger();
        } else {
            musicLast = now;
            volBeforePress = prev;
            if (musicStep < 0 || drop < musicStep) musicStep = drop;
        }
    }

    private void adjustMusic(int dir) {
        if (audio == null) return;
        try {
            ignoreVolUntil = SystemClock.uptimeMillis() + 400;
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
