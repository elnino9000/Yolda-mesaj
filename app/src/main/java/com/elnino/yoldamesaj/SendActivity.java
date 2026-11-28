package com.elnino.yoldamesaj;

import android.Manifest;
import android.animation.ObjectAnimator;
import android.animation.PropertyValuesHolder;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.KeyguardManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.speech.RecognitionListener;
import android.speech.RecognitionService;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Ses kısma tuşuna iki kez basınca açılan ekran.
 *  1) "Aşkıma mesaj gönder" komutunu dinler (istersen mesajı da aynı cümlede söyleyebilirsin).
 *  2) Kişiyi rehberden bulur, sonra mesajını dinler.
 *  3) Mesajı yazılı gösterir: GÖNDER'e basarsan WhatsApp'tan gider, yanlışsa mikrofonla tekrar söylersin.
 */
public class SendActivity extends Activity {

    static final String EXTRA_FRESH = "fresh";
    static volatile boolean visible = false;

    private static final int ST_CMD = 1, ST_PICK = 2, ST_MSG = 3, ST_CONFIRM = 4;
    private static final ComponentName GOOGLE_APP = new ComponentName(
            "com.google.android.googlequicksearchbox",
            "com.google.android.voicesearch.serviceapi.GoogleRecognitionService");
    private static final ComponentName GOOGLE_TTS = new ComponentName(
            "com.google.android.tts",
            "com.google.android.apps.speech.tts.googletts.service.GoogleTTSRecognitionService");

    private static final Pattern CMD = Pattern.compile(
            "^(.*?)\\s*\\b(?:bir\\s+)?(?:mesaj\\w*|whatsapp\\w*|vatsap\\w*)\\s+(?:gönder|at|yolla|ilet|yaz|geç)\\w*\\b\\s*(.*)$");
    private static final Pattern CMD_SHORT = Pattern.compile(
            "^(.*?)\\s+(?:yaz|gönder|yolla)\\b\\s*(.*)$");

    private final Handler h = new Handler(Looper.getMainLooper());
    private int state = ST_CMD;

    private List<Contacts.Person> people;
    private Contacts.Person target;
    private String message = "";

    // ekran parçaları
    private FrameLayout rootFrame;
    private LinearLayout box;
    private TextView title, sub, live, micBtn;
    private EditText msgEdit;
    private ObjectAnimator pulse;

    // konuşma tanıma
    private SpeechRecognizer rec;
    private final List<ComponentName> cands = new ArrayList<ComponentName>();
    private int candIdx = 0;
    private boolean listening = false;
    private int listenRound = 0;

    private final Runnable closeIdle = new Runnable() {
        @Override
        public void run() { finish(); }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        } else {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                    | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(Ui.BG);
        getWindow().setNavigationBarColor(Ui.BG);
        Prefs.log(this, "Mesaj ekranı açıldı" + (getIntent() != null && getIntent().getAction() != null
                && getIntent().getAction().contains("ASSIST") ? " (güç tuşu)" : ""));
        try {
            ((android.app.NotificationManager) getSystemService(NOTIFICATION_SERVICE)).cancel(KeyService.NOTIF_ID);
        } catch (Exception ignored) { }
        buildUi();
        buzz();
        start();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        // tekrar iki kez basıldı: baştan başla
        stopListening();
        start();
    }

    @Override
    protected void onResume() {
        super.onResume();
        visible = true;
    }

    @Override
    protected void onPause() {
        super.onPause();
        visible = false;
    }

    @Override
    protected void onDestroy() {
        visible = false;
        h.removeCallbacksAndMessages(null);
        destroyRecognizer();
        super.onDestroy();
    }

    private void start() {
        target = null;
        message = "";
        alternatives.clear();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            showInfo("İzin gerekli", "Uygulamayı açıp mikrofon ve rehber izinlerini ver.");
            return;
        }
        if (people == null) people = Contacts.load(this);
        showListen(ST_CMD, "Kime yazalım?", "Örnek: \"Aşkıma mesaj gönder, beş dakikaya oradayım\"");
        listenSoon();
    }

    // ---------------- Ekran ----------------

    private void buildUi() {
        rootFrame = new FrameLayout(this);
        rootFrame.setBackgroundColor(Ui.BG);
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 22);
        box.setPadding(p, Ui.dp(this, 40), p, p);
        sv.addView(box, new ViewGroup.LayoutParams(-1, -2));
        rootFrame.addView(sv, new FrameLayout.LayoutParams(-1, -1));
        setContentView(rootFrame);
    }

    private void clear() {
        box.removeAllViews();
        if (pulse != null) { pulse.cancel(); pulse = null; }
        msgEdit = null;
        live = null;
        micBtn = null;
    }

    private TextView closeRow() {
        TextView x = Ui.text(this, "✕  Kapat", 18, true, Ui.GRAY);
        x.setPadding(0, 0, 0, Ui.dp(this, 10));
        x.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { finish(); }
        });
        return x;
    }

    private void showListen(int st, String t, String s) {
        state = st;
        clear();
        box.addView(closeRow());
        title = Ui.text(this, t, 34, true, Color.WHITE);
        box.addView(title, Ui.lp(-1, -2, Ui.dp(this, 8)));
        sub = Ui.text(this, s, 18, false, Ui.GRAY);
        box.addView(sub, Ui.lp(-1, -2, Ui.dp(this, 8)));

        micBtn = bigMic();
        LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(Ui.dp(this, 150), Ui.dp(this, 150));
        ml.gravity = Gravity.CENTER_HORIZONTAL;
        ml.topMargin = Ui.dp(this, 40);
        box.addView(micBtn, ml);

        live = Ui.text(this, "", 28, true, Color.WHITE);
        live.setGravity(Gravity.CENTER);
        box.addView(live, Ui.lp(-1, -2, Ui.dp(this, 30)));
        idleTimer();
    }

    private TextView bigMic() {
        TextView m = Ui.text(this, "🎤", 60, false, Color.WHITE);
        m.setGravity(Gravity.CENTER);
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR, new int[]{Ui.GREEN, Ui.BLUE});
        g.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        m.setBackground(g);
        m.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (listening) stopListening(); else listenSoon();
            }
        });
        return m;
    }

    private void setPulse(boolean on) {
        if (micBtn == null) return;
        if (on) {
            if (pulse != null) return;
            pulse = ObjectAnimator.ofPropertyValuesHolder(micBtn,
                    PropertyValuesHolder.ofFloat("scaleX", 1f, 1.12f),
                    PropertyValuesHolder.ofFloat("scaleY", 1f, 1.12f));
            pulse.setDuration(550);
            pulse.setRepeatCount(ValueAnimator.INFINITE);
            pulse.setRepeatMode(ValueAnimator.REVERSE);
            pulse.start();
            micBtn.setAlpha(1f);
        } else {
            if (pulse != null) { pulse.cancel(); pulse = null; }
            micBtn.setScaleX(1f);
            micBtn.setScaleY(1f);
            micBtn.setAlpha(0.6f);
        }
    }

    private void showPicker(List<Contacts.Person> list, String said) {
        state = ST_PICK;
        clear();
        box.addView(closeRow());
        box.addView(Ui.text(this, "Hangisi?", 34, true, Color.WHITE), Ui.lp(-1, -2, Ui.dp(this, 8)));
        box.addView(Ui.text(this, "\"" + said + "\" için birden fazla kişi buldum.", 18, false, Ui.GRAY),
                Ui.lp(-1, -2, Ui.dp(this, 8)));
        int n = Math.min(5, list.size());
        for (int i = 0; i < n; i++) {
            final Contacts.Person p = list.get(i);
            TextView row = Ui.text(this, p.name + (p.onWhatsApp ? "" : "  (WhatsApp?)"), 24, true, Color.WHITE);
            int pd = Ui.dp(this, 18);
            row.setPadding(pd, pd, pd, pd);
            row.setBackground(Ui.round(Ui.CARD, Ui.dp(this, 18)));
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) { choose(p); }
            });
            box.addView(row, Ui.lp(-1, -2, Ui.dp(this, 12)));
        }
        TextView again = Ui.button(this, "🎤  Tekrar söyle", Ui.CARD2, Ui.CARD2);
        again.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { start(); }
        });
        box.addView(again, Ui.lp(-1, -2, Ui.dp(this, 24)));
        idleTimer();
    }

    private void showConfirm() {
        state = ST_CONFIRM;
        clear();
        box.addView(closeRow());

        TextView to = Ui.text(this, "Kime", 18, true, Ui.GRAY);
        box.addView(to, Ui.lp(-1, -2, Ui.dp(this, 6)));
        TextView name = Ui.text(this, target.name, 32, true, Ui.GREEN);
        name.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { start(); }
        });
        box.addView(name, Ui.lp(-1, -2, Ui.dp(this, 2)));

        box.addView(Ui.text(this, "Gönderilecek mesaj", 18, true, Ui.GRAY), Ui.lp(-1, -2, Ui.dp(this, 22)));
        msgEdit = new EditText(this);
        msgEdit.setText(message);
        msgEdit.setTextSize(28);
        msgEdit.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        msgEdit.setTextColor(Color.WHITE);
        msgEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        int pd = Ui.dp(this, 18);
        msgEdit.setPadding(pd, pd, pd, pd);
        msgEdit.setBackground(Ui.round(Ui.CARD, Ui.dp(this, 20)));
        box.addView(msgEdit, Ui.lp(-1, -2, Ui.dp(this, 8)));

        if (!alternatives.isEmpty()) {
            box.addView(Ui.text(this, "Yoksa bunu mu dedin?", 16, true, Ui.GRAY), Ui.lp(-1, -2, Ui.dp(this, 14)));
            int n = Math.min(3, alternatives.size());
            for (int k = 0; k < n; k++) {
                final String a = alternatives.get(k);
                TextView alt = Ui.text(this, a, 20, true, Color.WHITE);
                int ap = Ui.dp(this, 14);
                alt.setPadding(ap, ap, ap, ap);
                alt.setBackground(Ui.round(Ui.CARD2, Ui.dp(this, 16)));
                alt.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        String old = msgEdit.getText().toString();
                        alternatives.remove(a);
                        if (!old.isEmpty()) alternatives.add(0, old);
                        message = a;
                        showConfirm();
                    }
                });
                box.addView(alt, Ui.lp(-1, -2, Ui.dp(this, 8)));
            }
        }

        TextView send = Ui.button(this, "GÖNDER  ➤", Ui.GREEN, 0xFF00B894);
        send.setTextSize(28);
        send.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { sendNow(); }
        });
        box.addView(send, Ui.lp(-1, Ui.dp(this, 96), Ui.dp(this, 26)));

        TextView again = Ui.button(this, "🎤  Yeniden söyle", Ui.BLUE, Ui.PURPLE);
        again.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showListen(ST_MSG, target.name, "Mesajını yeniden söyle");
                listenSoon();
            }
        });
        box.addView(again, Ui.lp(-1, Ui.dp(this, 80), Ui.dp(this, 14)));

        TextView cancel = Ui.button(this, "İptal", Ui.CARD2, Ui.CARD2);
        cancel.setTextColor(Ui.RED);
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { finish(); }
        });
        box.addView(cancel, Ui.lp(-1, -2, Ui.dp(this, 14)));
        idleTimer();
    }

    private void showInfo(String t, String s) {
        clear();
        box.addView(closeRow());
        box.addView(Ui.text(this, t, 32, true, Color.WHITE), Ui.lp(-1, -2, Ui.dp(this, 8)));
        box.addView(Ui.text(this, s, 20, false, Ui.GRAY), Ui.lp(-1, -2, Ui.dp(this, 10)));
        idleTimer();
    }

    private void idleTimer() {
        h.removeCallbacks(closeIdle);
        h.postDelayed(closeIdle, 90000);
    }

    // ---------------- Akış ----------------

    /** "aşkıma mesaj gönder beş dakikaya oradayım" → {"aşkıma", "beş dakikaya oradayım"} */
    private String[] parseCmd(String text) {
        String t = text.trim();
        String low = t.toLowerCase(new Locale("tr", "TR"));
        String who, msg = "";
        Matcher m = CMD.matcher(low);
        if (m.find()) {
            who = m.group(1);
            msg = t.length() == low.length() ? t.substring(m.start(2)) : m.group(2);
        } else {
            Matcher m2 = CMD_SHORT.matcher(low);
            if (m2.find()) {
                who = m2.group(1);
                msg = t.length() == low.length() ? t.substring(m2.start(2)) : m2.group(2);
            } else {
                who = low;
            }
        }
        who = who.replaceAll("(whatsapp|vatsap|watsap)\\S*", "").replaceAll("\\s+", " ").trim();
        return new String[]{who, msg};
    }

    /** Birden fazla tahmin geldiyse rehberle en iyi eşleşeni seç, diğerlerini seçenek olarak sakla. */
    private void onHeardAll(ArrayList<String> r) {
        alternatives.clear();
        if (state == ST_CMD) {
            String best = r.get(0);
            if (r.size() > 1 && people != null) {
                double bestScore = -1;
                for (String alt : r) {
                    String who = parseCmd(alt)[0];
                    if (who.isEmpty()) continue;
                    List<Contacts.Person> f = Contacts.match(people, who);
                    double sc = f.isEmpty() ? 0 : f.get(0).score;
                    if (sc > bestScore + 0.02) { bestScore = sc; best = alt; }
                }
            }
            String bestMsg = cleanMsg(parseCmd(best)[1]);
            for (String alt : r) {
                if (alt.equals(best)) continue;
                String m = cleanMsg(parseCmd(alt)[1]);
                if (!m.isEmpty() && !m.equals(bestMsg) && !alternatives.contains(m)) alternatives.add(m);
            }
            if (live != null) live.setText(best);
            onHeard(best);
            return;
        }
        String first = cleanMsg(r.get(0));
        for (int k = 1; k < r.size(); k++) {
            String a = cleanMsg(r.get(k));
            if (!a.isEmpty() && !a.equals(first) && !alternatives.contains(a)) alternatives.add(a);
        }
        onHeard(r.get(0));
    }

    private final ArrayList<String> alternatives = new ArrayList<String>();

    private void onHeard(String text) {
        String t = text.trim();
        if (state == ST_CMD) {
            String low = t.toLowerCase(new Locale("tr", "TR"));
            String who = null, msg = "";
            Matcher m = CMD.matcher(low);
            if (m.find()) {
                who = m.group(1);
                msg = t.length() == low.length() ? t.substring(m.start(2)) : m.group(2);
            } else {
                Matcher m2 = CMD_SHORT.matcher(low);
                if (m2.find()) {
                    who = m2.group(1);
                    msg = t.length() == low.length() ? t.substring(m2.start(2)) : m2.group(2);
                } else {
                    who = low; // sadece isim söylendi
                }
            }
            who = who.replaceAll("(whatsapp|vatsap|watsap)\\S*", "").replaceAll("\\s+", " ").trim();
            message = cleanMsg(msg);
            if (who.isEmpty()) {
                showListen(ST_CMD, "Kime yazalım?", "Kişinin adını rehberdeki gibi söyle");
                live.setText("Kişiyi anlayamadım");
                listenSoon();
                return;
            }
            List<Contacts.Person> found = Contacts.match(people, who);
            if (found.isEmpty()) {
                showListen(ST_CMD, "Bulamadım", "Rehberde \"" + who + "\" yok. Tekrar söyle.");
                listenSoon();
                return;
            }
            Contacts.Person best = found.get(0);
            boolean clear = found.size() == 1
                    || best.score - found.get(1).score >= 0.06
                    || (best.score >= 0.99 && found.get(1).score < 0.99);
            if (!clear) {
                showPicker(found, who);
                return;
            }
            choose(best);
        } else if (state == ST_MSG) {
            message = cleanMsg(t);
            if (message.isEmpty()) {
                live.setText("Duyamadım, tekrar söyle");
                listenSoon();
                return;
            }
            showConfirm();
        }
    }

    private String cleanMsg(String m) {
        if (m == null) return "";
        String x = m.trim().replaceAll("^[,.:;\\s]+", "");
        if (x.isEmpty()) return x;
        return x.substring(0, 1).toUpperCase(new Locale("tr", "TR")) + x.substring(1);
    }

    private void choose(Contacts.Person p) {
        target = p;
        if (p.phone == null) {
            showInfo("Numara yok", p.name + " için rehberde telefon numarası bulamadım.");
            return;
        }
        if (!message.isEmpty()) {
            showConfirm();
            return;
        }
        showListen(ST_MSG, p.name, "Şimdi mesajını söyle");
        if (Prefs.autoListenMessage(this)) listenSoon();
        else { setPulse(false); live.setText("Konuşmak için mikrofona dokun"); }
    }

    private void sendNow() {
        if (msgEdit != null) message = msgEdit.getText().toString().trim();
        if (message.isEmpty()) {
            Toast.makeText(this, "Mesaj boş", Toast.LENGTH_SHORT).show();
            return;
        }
        stopListening();
        KeyguardManager km = (KeyguardManager) getSystemService(KEYGUARD_SERVICE);
        if (km != null && km.isKeyguardLocked() && Build.VERSION.SDK_INT >= 26) {
            km.requestDismissKeyguard(this, new KeyguardManager.KeyguardDismissCallback() {
                @Override
                public void onDismissSucceeded() { openWhatsApp(); }

                @Override
                public void onDismissCancelled() {
                    Toast.makeText(SendActivity.this, "Kilit açılmadı, gönderilmedi", Toast.LENGTH_SHORT).show();
                }

                @Override
                public void onDismissError() { openWhatsApp(); }
            });
        } else {
            openWhatsApp();
        }
    }

    private void openWhatsApp() {
        String pkg = installed("com.whatsapp") ? "com.whatsapp"
                : installed("com.whatsapp.w4b") ? "com.whatsapp.w4b" : null;
        if (pkg == null) {
            showInfo("WhatsApp yok", "Telefonda WhatsApp bulunamadı.");
            return;
        }
        try {
            String url = "https://api.whatsapp.com/send?phone=" + target.phone
                    + "&text=" + URLEncoder.encode(message, "UTF-8");
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.setPackage(pkg);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (KeyService.instance != null) KeyService.requestSend();
            else Toast.makeText(this, "Erişilebilirlik kapalı: Gönder'e sen bas", Toast.LENGTH_LONG).show();
            startActivity(i);
            finish();
        } catch (Exception e) {
            showInfo("Açılamadı", "WhatsApp açılamadı: " + e.getMessage());
        }
    }

    private boolean installed(String p) {
        try {
            getPackageManager().getPackageInfo(p, 0);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    // ---------------- Konuşma tanıma ----------------

    private void buildCandidates() {
        cands.clear();
        PackageManager pm = getPackageManager();
        // önce Google'ın internetli tanıyıcısı (en doğru ve gürültüye en dayanıklı)
        addIf(pm, GOOGLE_APP);
        addIf(pm, GOOGLE_TTS);
        String good = Prefs.goodRecognizer(this);
        if (good != null) {
            ComponentName c = ComponentName.unflattenFromString(good);
            if (c != null) addIf(pm, c);
        }
        if (!cands.contains(null)) cands.add(null); // sistem varsayılanı
        try {
            List<ResolveInfo> all = pm.queryIntentServices(new Intent(RecognitionService.SERVICE_INTERFACE), 0);
            for (ResolveInfo ri : all) {
                addIf(pm, new ComponentName(ri.serviceInfo.packageName, ri.serviceInfo.name));
            }
        } catch (Exception ignored) { }
    }

    private boolean exists(PackageManager pm, ComponentName c) {
        try {
            pm.getServiceInfo(c, 0);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void addIf(PackageManager pm, ComponentName c) {
        if (!cands.contains(c) && exists(pm, c)) cands.add(c);
    }

    private void listenSoon() {
        if (cands.isEmpty()) buildCandidates();
        final int round = ++listenRound;
        beep();
        h.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (round == listenRound && !isFinishing()) startListening();
            }
        }, 280);
    }

    private void startListening() {
        destroyRecognizer();
        if (candIdx >= cands.size()) candIdx = 0;
        final ComponentName c = cands.get(candIdx);
        try {
            rec = c == null ? SpeechRecognizer.createSpeechRecognizer(this)
                    : SpeechRecognizer.createSpeechRecognizer(this, c);
        } catch (Exception e) {
            nextRecognizer();
            return;
        }
        rec.setRecognitionListener(new RecognitionListener() {
            @Override public void onReadyForSpeech(Bundle params) {
                listening = true;
                setPulse(true);
                if (live != null) live.setText("Dinliyorum…");
            }
            @Override public void onBeginningOfSpeech() { }
            @Override public void onRmsChanged(float rmsdB) { }
            @Override public void onBufferReceived(byte[] buffer) { }
            @Override public void onEndOfSpeech() {
                setPulse(false);
            }
            @Override public void onError(int error) {
                listening = false;
                setPulse(false);
                if (error == SpeechRecognizer.ERROR_NO_MATCH
                        || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                    if (live != null) live.setText("Duyamadım. Mikrofona dokunup tekrar söyle.");
                    return;
                }
                if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                    if (live != null) live.setText("Mikrofon izni yok");
                    return;
                }
                if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) {
                    h.postDelayed(new Runnable() {
                        @Override public void run() { startListening(); }
                    }, 500);
                    return;
                }
                nextRecognizer();
            }
            @Override public void onResults(Bundle results) {
                listening = false;
                setPulse(false);
                ArrayList<String> r = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                if (r == null || r.isEmpty() || r.get(0).trim().isEmpty()) {
                    if (live != null) live.setText("Duyamadım. Mikrofona dokunup tekrar söyle.");
                    return;
                }
                Prefs.setGoodRecognizer(SendActivity.this, c == null ? null : c.flattenToString());
                Prefs.log(SendActivity.this, "Ses tanıma: " + (c == null ? "telefonun varsayılanı" : c.getPackageName())
                        + " → \"" + r.get(0) + "\"");
                if (live != null) live.setText(r.get(0));
                onHeardAll(r);
            }
            @Override public void onPartialResults(Bundle partial) {
                ArrayList<String> r = partial.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                if (r != null && !r.isEmpty() && live != null && !r.get(0).isEmpty()) live.setText(r.get(0));
            }
            @Override public void onEvent(int eventType, Bundle params) { }
        });
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "tr-TR");
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "tr-TR");
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5);
        i.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false); // internetli tanıma daha doğru
        if (Build.VERSION.SDK_INT >= 33 && state == ST_CMD && people != null) {
            // rehberdeki isimleri tanıyıcıya önceden söyle
            ArrayList<String> names = new ArrayList<String>();
            for (Contacts.Person p : people) {
                if (p.onWhatsApp && names.size() < 400) names.add(p.name);
            }
            for (Contacts.Person p : people) {
                if (!p.onWhatsApp && names.size() < 400) names.add(p.name);
            }
            i.putStringArrayListExtra("android.speech.extra.BIASING_STRINGS", names);
        }
        i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L);
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L);
        try {
            rec.startListening(i);
        } catch (Exception e) {
            nextRecognizer();
        }
    }

    private void nextRecognizer() {
        candIdx++;
        if (candIdx >= cands.size()) {
            candIdx = 0;
            if (live != null) live.setText("Ses tanıma çalışmadı. Mikrofona dokunup tekrar dene.");
            return;
        }
        startListening();
    }

    private void stopListening() {
        listenRound++;
        listening = false;
        setPulse(false);
        destroyRecognizer();
    }

    private void destroyRecognizer() {
        if (rec != null) {
            try { rec.cancel(); } catch (Exception ignored) { }
            try { rec.destroy(); } catch (Exception ignored) { }
            rec = null;
        }
    }

    // ---------------- Geri bildirim ----------------

    private void beep() {
        try {
            final ToneGenerator tg = new ToneGenerator(AudioManager.STREAM_MUSIC, 70);
            tg.startTone(ToneGenerator.TONE_PROP_BEEP, 150);
            h.postDelayed(new Runnable() {
                @Override public void run() { tg.release(); }
            }, 400);
        } catch (Exception ignored) { }
    }

    private void buzz() {
        try {
            Vibrator v = (Vibrator) getSystemService(VIBRATOR_SERVICE);
            if (v == null) return;
            if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(60, 200));
            else v.vibrate(60);
        } catch (Exception ignored) { }
    }
}
