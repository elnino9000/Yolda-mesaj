package com.elnino.yoldamesaj;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/**
 * Ön plan servisi: Xiaomi'nin uygulamayı ekran kapalıyken dondurmasını engeller.
 * Ekran kapalıyken duyulmayan (tamamen sessiz) ses çalar; böylece ses tuşları uygulamaya ulaşır.
 * Ekran açıkken hiçbir şey çalmaz.
 */
public class SilenceService extends Service {

    static final int NOTIF_ID = 78;
    private AudioTrack track;
    private PowerManager.WakeLock wl;

    private final BroadcastReceiver screen = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            if (Intent.ACTION_SCREEN_OFF.equals(i.getAction())) play();
            else stopPlay();
        }
    };

    static void start(Context c) {
        if (!Prefs.enabled(c) || !Prefs.screenOff(c)) return;
        try {
            Intent i = new Intent(c, SilenceService.class);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Exception e) {
            Prefs.log(c, "Arka plan servisi başlatılamadı: " + e.getMessage());
        }
    }

    static void stop(Context c) {
        try { c.stopService(new Intent(c, SilenceService.class)); } catch (Exception ignored) { }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm != null) {
            NotificationChannel ch = new NotificationChannel("arka", "Tuş dinleme (gizleyebilirsin)",
                    NotificationManager.IMPORTANCE_MIN);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        PendingIntent pi = PendingIntent.getActivity(this, 2, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, "arka") : new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("Yolda Mesaj hazır")
                .setContentText("Ses kısma tuşuna iki kez bas")
                .setContentIntent(pi)
                .setOngoing(true)
                .setPriority(Notification.PRIORITY_MIN);
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, b.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(NOTIF_ID, b.build());
            }
        } catch (Exception e) {
            Prefs.log(this, "Ön plan servisi açılamadı: " + e.getMessage());
            stopSelf();
            return;
        }
        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screen, f, Context.RECEIVER_EXPORTED);
        else registerReceiver(screen, f);
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (pm != null && !pm.isInteractive()) play();
        Prefs.log(this, "Arka plan servisi çalışıyor");
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    private void play() {
        if (track != null) return;
        try {
            int rate = 8000, n = rate / 2;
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
            track = t;
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null) {
                wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "YoldaMesaj:ses");
                wl.acquire(6 * 60 * 60 * 1000L);
            }
        } catch (Exception e) {
            Prefs.log(this, "Sessiz ses çalınamadı: " + e.getMessage());
        }
    }

    private void stopPlay() {
        if (track != null) {
            try { track.stop(); } catch (Exception ignored) { }
            try { track.release(); } catch (Exception ignored) { }
            track = null;
        }
        if (wl != null) {
            try { if (wl.isHeld()) wl.release(); } catch (Exception ignored) { }
            wl = null;
        }
    }

    @Override
    public void onDestroy() {
        try { unregisterReceiver(screen); } catch (Exception ignored) { }
        stopPlay();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
