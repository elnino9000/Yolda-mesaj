package com.elnino.yoldamesaj;

import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.AutomaticGainControl;
import android.media.audiofx.NoiseSuppressor;
import android.os.Handler;
import android.os.Looper;

import java.io.ByteArrayOutputStream;

/**
 * Kendi mikrofon kaydımız: telefonun gürültü engelleme, otomatik ses seviyesi ve yankı
 * engelleme özellikleri açık. Konuşma bitince (1,5 sn sessizlik) kendiliğinden durur.
 * Sonuç: 16 kHz mono WAV.
 */
final class VoiceRecorder {

    interface Listener {
        void onLevel(float level);      // 0..1
        void onSpeechStart();
        void onDone(byte[] wav, String effects);
        void onError(String msg);
    }

    private static final int RATE = 16000;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean running = false;
    private volatile boolean stopNow = false;
    private Thread thread;

    boolean isRunning() { return running; }

    private int maxSeconds = 15;

    void start(final Listener l) { start(l, 15); }

    void start(final Listener l, int maxSec) {
        if (running) return;
        maxSeconds = maxSec;
        running = true;
        stopNow = false;
        thread = new Thread(new Runnable() {
            @Override
            public void run() { loop(l); }
        }, "kayit");
        thread.start();
    }

    /** Elle durdur: o ana kadar söyleneni gönderir. */
    void finish() { stopNow = true; }

    /** İptal: sonuç gönderilmez. */
    void cancel() {
        running = false;
        stopNow = true;
    }

    private void loop(final Listener l) {
        AudioRecord ar = null;
        NoiseSuppressor ns = null;
        AutomaticGainControl agc = null;
        AcousticEchoCanceler aec = null;
        StringBuilder fx = new StringBuilder();
        try {
            int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            int buf = Math.max(min, RATE); // en az yarım saniye
            ar = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, buf);
            if (ar.getState() != AudioRecord.STATE_INITIALIZED) {
                ar.release();
                ar = new AudioRecord(MediaRecorder.AudioSource.MIC, RATE,
                        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, buf);
            }
            int sid = ar.getAudioSessionId();
            if (NoiseSuppressor.isAvailable()) {
                ns = NoiseSuppressor.create(sid);
                if (ns != null) { ns.setEnabled(true); fx.append("gürültü engelleme"); }
            }
            if (AutomaticGainControl.isAvailable()) {
                agc = AutomaticGainControl.create(sid);
                if (agc != null) { agc.setEnabled(true); fx.append(fx.length() > 0 ? ", " : "").append("ses dengeleme"); }
            }
            if (AcousticEchoCanceler.isAvailable()) {
                aec = AcousticEchoCanceler.create(sid);
                if (aec != null) { aec.setEnabled(true); fx.append(fx.length() > 0 ? ", " : "").append("yankı engelleme"); }
            }
            ar.startRecording();

            ByteArrayOutputStream pcm = new ByteArrayOutputStream();
            short[] frame = new short[RATE / 50]; // 20 ms
            byte[] bytes = new byte[frame.length * 2];
            double floor = 0;
            int frames = 0;
            boolean speech = false;
            int speechFrames = 0;
            int silentFrames = 0;
            boolean forceSend = false;
            double speechLevel = 0;       // konuşmanın ortalama gücü
            final int calib = 15;         // ilk 300 ms ortam sesi ölçümü
            final int endSilence = 40;    // 0,8 sn konuşma yok → bitti
            final int maxFrames = 50 * maxSeconds;
            final int noSpeechMax = 50 * 5; // 5 sn konuşma başlangıcı fark edilmezse yine de gönder

            while (running && !stopNow) {
                int n = ar.read(frame, 0, frame.length);
                if (n <= 0) continue;
                double sum = 0;
                for (int i = 0; i < n; i++) {
                    sum += (double) frame[i] * frame[i];
                    bytes[i * 2] = (byte) (frame[i] & 0xff);
                    bytes[i * 2 + 1] = (byte) ((frame[i] >> 8) & 0xff);
                }
                pcm.write(bytes, 0, n * 2);
                double rms = Math.sqrt(sum / n);
                frames++;
                if (frames <= calib) {
                    floor = floor == 0 ? rms : (floor * 0.8 + rms * 0.2);
                    continue;
                }
                // gürültülü ortamda da konuşmayı fark etmek için düşük eşik
                double startTh = Math.max(floor * 1.6, 250);
                double stopTh = Math.max(floor * 1.25, 180);
                if (!speech) {
                    if (rms > startTh) {
                        if (++speechFrames >= 3) {
                            speech = true;
                            main.post(new Runnable() { @Override public void run() { l.onSpeechStart(); } });
                        }
                    } else {
                        speechFrames = 0;
                        if (rms < floor * 1.3) floor = floor * 0.97 + rms * 0.03; // ortam sesi yavaşça güncellenir
                    }
                    if (frames > noSpeechMax) { forceSend = true; break; }
                } else {
                    // arkada müzik/radyo varsa: konuşmanın gücünün %45'inin altı "sessizlik" sayılır
                    if (rms > stopTh) speechLevel = speechLevel == 0 ? rms : speechLevel * 0.95 + rms * 0.05;
                    double endTh = Math.max(stopTh, speechLevel * 0.5);
                    if (rms < endTh) silentFrames++; else silentFrames = 0;
                    if (silentFrames >= endSilence) break;
                }
                if (frames >= maxFrames) break;
                final float lv = (float) Math.min(1.0, rms / 6000.0);
                if (frames % 3 == 0) main.post(new Runnable() { @Override public void run() { l.onLevel(lv); } });
            }
            try { ar.stop(); } catch (Exception ignored) { }
            final boolean cancelled = !running;
            final boolean heard = speech || stopNow || forceSend;
            final String levels = " | ortam " + Math.round(floor) + ", ses " + Math.round(speechLevel)
                    + (speech ? "" : ", konuşma başlangıcı fark edilmedi");
            final byte[] wav = wav(pcm.toByteArray());
            final String effects = (fx.length() == 0 ? "efekt yok" : fx.toString()) + levels;
            running = false;
            if (cancelled) return;
            main.post(new Runnable() {
                @Override
                public void run() {
                    if (!heard) l.onError("Duyamadım. Mikrofona dokunup tekrar söyle.");
                    else l.onDone(wav, effects);
                }
            });
        } catch (final Exception e) {
            running = false;
            main.post(new Runnable() { @Override public void run() { l.onError("Mikrofon açılamadı: " + e.getMessage()); } });
        } finally {
            try { if (ns != null) ns.release(); } catch (Exception ignored) { }
            try { if (agc != null) agc.release(); } catch (Exception ignored) { }
            try { if (aec != null) aec.release(); } catch (Exception ignored) { }
            try { if (ar != null) ar.release(); } catch (Exception ignored) { }
        }
    }

    private static byte[] wav(byte[] pcm) {
        int len = pcm.length;
        byte[] out = new byte[44 + len];
        int byteRate = RATE * 2;
        put(out, 0, "RIFF"); le32(out, 4, 36 + len); put(out, 8, "WAVE");
        put(out, 12, "fmt "); le32(out, 16, 16); le16(out, 20, 1); le16(out, 22, 1);
        le32(out, 24, RATE); le32(out, 28, byteRate); le16(out, 32, 2); le16(out, 34, 16);
        put(out, 36, "data"); le32(out, 40, len);
        System.arraycopy(pcm, 0, out, 44, len);
        return out;
    }

    private static void put(byte[] b, int o, String s) { for (int i = 0; i < 4; i++) b[o + i] = (byte) s.charAt(i); }
    private static void le32(byte[] b, int o, int v) { b[o] = (byte) v; b[o + 1] = (byte) (v >> 8); b[o + 2] = (byte) (v >> 16); b[o + 3] = (byte) (v >> 24); }
    private static void le16(byte[] b, int o, int v) { b[o] = (byte) v; b[o + 1] = (byte) (v >> 8); }
}
