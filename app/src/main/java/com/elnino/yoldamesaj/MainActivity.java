package com.elnino.yoldamesaj;

import android.Manifest;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/** Kurulum ekranı: izinler, ayarlar ve deneme düğmesi. */
public class MainActivity extends Activity {

    private LinearLayout box;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(Ui.BG);
        getWindow().setNavigationBarColor(Ui.BG);
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Ui.BG);
        box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 20);
        box.setPadding(p, Ui.dp(this, 36), p, Ui.dp(this, 40));
        sv.addView(box, new ViewGroup.LayoutParams(-1, -2));
        setContentView(sv);
    }

    @Override
    protected void onResume() {
        super.onResume();
        render();
    }

    private void render() {
        box.removeAllViews();
        box.addView(Ui.text(this, "Yolda Mesaj", 38, true, Color.WHITE));
        String ver = "";
        try { ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception ignored) { }
        box.addView(Ui.text(this, "Sürüm " + ver, 15, true, Ui.GREEN));
        SilenceService.start(this);
        box.addView(Ui.text(this,
                "Ses kısma tuşuna iki kez hızlıca bas → \"Aşkıma mesaj gönder\" de → mesajını söyle → "
                        + "yazılı halini gör → GÖNDER. Mesaj WhatsApp'tan gider.",
                18, false, Ui.GRAY), Ui.lp(-1, -2, Ui.dp(this, 8)));

        boolean perms = hasPerms();
        boolean acc = accessibilityOn();
        boolean bat = batteryFree();

        section("KURULUM");
        step(perms, "1. Mikrofon, rehber ve bildirim izni",
                "Konuşmanı duymak, kişiyi rehberden bulmak ve ekran kapalıyken ekranı açabilmek için.",
                "İzin ver", new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        if (android.os.Build.VERSION.SDK_INT >= 33) {
                            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO,
                                    Manifest.permission.READ_CONTACTS, "android.permission.POST_NOTIFICATIONS"}, 1);
                        } else {
                            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO,
                                    Manifest.permission.READ_CONTACTS}, 1);
                        }
                    }
                });
        step(acc, "2. Erişilebilirlik iznini aç",
                "Listede \"Yolda Mesaj\"ı bul ve aç. Tuşu bununla duyar, WhatsApp'ta Gönder'e bununla basar.\n"
                        + "Gri/kilitliyse: Ayarlar › Uygulamalar › Yolda Mesaj › sağ üstteki ⋮ › "
                        + "\"Kısıtlı ayarlara izin ver\", sonra tekrar dene.",
                "Ayarları aç", new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        open(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                    }
                });
        step(bat, "3. Pil kısıtlamasını kaldır",
                "Xiaomi uygulamayı arka planda kapatmasın diye. Pil harcamaz; sadece tuşu bekler.",
                "Kaldır", new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                Uri.parse("package:" + getPackageName()));
                        if (!open(i)) open(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                    }
                });
        step(false, "4. Xiaomi izinleri",
                "Açılan sayfada şunları AÇ:\n• Kilit ekranında göster\n• Arka planda çalışırken açılır pencere göster\n"
                        + "• Otomatik başlatma (varsa)",
                "İzinleri aç", new View.OnClickListener() {
                    @Override public void onClick(View v) { openXiaomiPerms(); }
                });
        step(false, "5. Kamera kısayolunu kapat",
                "Xiaomi'de ses kısmaya iki kez basmak kamerayı açıyor olabilir. "
                        + "Ayarlar › Kilit ekranı (veya Ek ayarlar › Düğme kısayolları) › "
                        + "\"Kamerayı başlat\" seçeneğini KAPAT.",
                "Ayarları aç", new View.OnClickListener() {
                    @Override public void onClick(View v) { open(new Intent(Settings.ACTION_SETTINGS)); }
                });

        boolean asst = isAssistant();
        step(asst, "6. Güç tuşu kısayolu (ekran kapalıyken)",
                "Xiaomi ekran kapalıyken ses tuşunu uygulamalara vermiyor. Bunun yerine güç tuşunu "
                        + "yarım saniye basılı tut: ekran kapalı da olsa mesaj ekranı açılır.\n"
                        + "Açılan sayfada \"Dijital asistan uygulaması\" (veya \"Varsayılan dijital yardımcı\") "
                        + "kısmından Yolda Mesaj'ı seç.",
                "Ayarları aç", new View.OnClickListener() {
                    @Override public void onClick(View v) { openAssistantSettings(); }
                });

        aiCard();

        section("AYARLAR");
        toggle("Uygulama açık", "Kapatırsan ses kısma tuşu normal çalışır.",
                Prefs.enabled(this), new Switch.OnCheckedChangeListener() {
                    @Override public void onCheckedChanged(android.widget.CompoundButton b, boolean v) {
                        Prefs.setEnabled(MainActivity.this, v);
                        if (v) SilenceService.start(MainActivity.this); else SilenceService.stop(MainActivity.this);
                    }
                });
        toggle("Ekran kapalıyken ses tuşu (deneysel)",
                "Senin telefonda çalışmadı. Açarsan kalıcı bir bildirim çıkar. Güç tuşu kısayolunu kullan.",
                Prefs.screenOff(this), new Switch.OnCheckedChangeListener() {
                    @Override public void onCheckedChanged(android.widget.CompoundButton b, boolean v) {
                        Prefs.setScreenOff(MainActivity.this, v);
                        if (v) SilenceService.start(MainActivity.this); else SilenceService.stop(MainActivity.this);
                    }
                });
        toggle("Kişiden sonra hemen dinlesin", "Kapalıysa mesaj için mikrofona dokunursun.",
                Prefs.autoListenMessage(this), new Switch.OnCheckedChangeListener() {
                    @Override public void onCheckedChanged(android.widget.CompoundButton b, boolean v) {
                        Prefs.setAutoListenMessage(MainActivity.this, v);
                    }
                });

        TextView test = Ui.button(this, "🎤  Şimdi dene", Ui.GREEN, Ui.BLUE);
        test.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!hasPerms()) {
                    Toast.makeText(MainActivity.this, "Önce 1. adımdaki izinleri ver", Toast.LENGTH_SHORT).show();
                    return;
                }
                startActivity(new Intent(MainActivity.this, SendActivity.class));
            }
        });
        box.addView(test, Ui.lp(-1, Ui.dp(this, 76), Ui.dp(this, 28)));

        TextView note = Ui.text(this,
                "İpucu: Mesajı aynı cümlede de söyleyebilirsin: \"Furkan'a mesaj gönder, raporları gönderdin mi\".\n"
                        + "Telefon kilitliyse GÖNDER'e bastığında parmak izinle kilidi açman istenir.",
                16, false, Ui.GRAY);
        box.addView(note, Ui.lp(-1, -2, Ui.dp(this, 16)));
        addLog();
    }

    private void addLog() {
        section("SON OLAYLAR");
        String l = Prefs.logText(this);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 16);
        card.setPadding(p, p, p, p);
        card.setBackground(Ui.round(Ui.CARD, Ui.dp(this, 20)));
        card.addView(Ui.text(this, l.isEmpty() ? "Henüz bir şey yok" : l, 15, true, Color.WHITE));
        TextView clr = Ui.text(this, "Temizle", 16, true, Ui.BLUE);
        clr.setPadding(0, Ui.dp(this, 12), 0, 0);
        clr.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { Prefs.clearLog(MainActivity.this); render(); }
        });
        card.addView(clr);
        box.addView(card, Ui.lp(-1, -2, Ui.dp(this, 12)));
    }

    /** Yapay zekâ ses tanıma: Gemini anahtarı. */
    private void aiCard() {
        section("EN İYİ SES TANIMA (YAPAY ZEKÂ)");
        final boolean has = !Prefs.geminiKey(this).isEmpty();
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 18);
        card.setPadding(p, p, p, p);
        card.setBackground(Ui.round(Ui.CARD, Ui.dp(this, 20)));
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(Ui.text(this, "Google Gemini ile anla", 21, true, Color.WHITE),
                new LinearLayout.LayoutParams(0, -2, 1f));
        row.addView(Ui.text(this, has ? "✓ Açık" : "Kapalı", 20, true, has ? Ui.GREEN : Ui.GRAY));
        card.addView(row);
        card.addView(Ui.text(this,
                "Gürültü engelleme açık mikrofonla kaydeder, sesi Google'ın yapay zekâsı yazıya döker. "
                        + "Araç gürültüsünde bile çok daha doğru anlar, rehberden kişiyi kendisi bulur. Ücretsizdir; "
                        + "sadece bir kez anahtar alman gerekir.\n"
                        + "Not: Ücretsiz kullanımda Google kayıtları ürünlerini geliştirmek için kullanabilir. "
                        + "İnternet yoksa telefonun normal ses tanıması kullanılır.",
                16, false, Ui.GRAY), Ui.lp(-1, -2, Ui.dp(this, 6)));

        TextView get = Ui.button(this, "1) Ücretsiz anahtar al", Ui.BLUE, Ui.PURPLE);
        get.setTextSize(18);
        get.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                open(new Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/apikey")));
            }
        });
        card.addView(get, Ui.lp(-1, -2, Ui.dp(this, 12)));

        final android.widget.EditText key = new android.widget.EditText(this);
        key.setHint("2) Anahtarı buraya yapıştır");
        key.setHintTextColor(Ui.GRAY);
        key.setTextColor(Color.WHITE);
        key.setTextSize(16);
        key.setSingleLine(true);
        key.setText(Prefs.geminiKey(this));
        int kp = Ui.dp(this, 14);
        key.setPadding(kp, kp, kp, kp);
        key.setBackground(Ui.round(Ui.CARD2, Ui.dp(this, 14)));
        card.addView(key, Ui.lp(-1, -2, Ui.dp(this, 12)));

        TextView save = Ui.button(this, "3) Kaydet", Ui.GREEN, 0xFF00B894);
        save.setTextSize(18);
        save.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String k = key.getText().toString().trim();
                Prefs.setGeminiKey(MainActivity.this, k);
                Toast.makeText(MainActivity.this, k.isEmpty() ? "Yapay zekâ kapatıldı" : "Kaydedildi. Şimdi dene'ye bas.",
                        Toast.LENGTH_SHORT).show();
                render();
            }
        });
        card.addView(save, Ui.lp(-1, -2, Ui.dp(this, 10)));
        box.addView(card, Ui.lp(-1, -2, Ui.dp(this, 12)));
    }

    private void section(String s) {
        TextView t = Ui.text(this, s, 15, true, Ui.GRAY);
        box.addView(t, Ui.lp(-1, -2, Ui.dp(this, 30)));
    }

    private void step(boolean done, String title, String desc, String btn, View.OnClickListener l) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 18);
        card.setPadding(p, p, p, p);
        card.setBackground(Ui.round(Ui.CARD, Ui.dp(this, 20)));

        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = Ui.text(this, title, 21, true, Color.WHITE);
        row.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        if (done) row.addView(Ui.text(this, "✓", 26, true, Ui.GREEN));
        card.addView(row);

        card.addView(Ui.text(this, desc, 16, false, Ui.GRAY), Ui.lp(-1, -2, Ui.dp(this, 6)));
        if (!done) {
            TextView b = Ui.button(this, btn, Ui.BLUE, Ui.PURPLE);
            b.setTextSize(18);
            int bp = Ui.dp(this, 12);
            b.setPadding(bp, bp, bp, bp);
            b.setOnClickListener(l);
            card.addView(b, Ui.lp(-1, -2, Ui.dp(this, 12)));
        }
        box.addView(card, Ui.lp(-1, -2, Ui.dp(this, 12)));
    }

    private void toggle(String title, String desc, boolean on, Switch.OnCheckedChangeListener l) {
        LinearLayout card = new LinearLayout(this);
        card.setGravity(Gravity.CENTER_VERTICAL);
        int p = Ui.dp(this, 18);
        card.setPadding(p, p, p, p);
        card.setBackground(Ui.round(Ui.CARD, Ui.dp(this, 20)));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(Ui.text(this, title, 20, true, Color.WHITE));
        col.addView(Ui.text(this, desc, 15, false, Ui.GRAY));
        card.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));
        Switch s = new Switch(this);
        s.setChecked(on);
        s.setOnCheckedChangeListener(l);
        card.addView(s);
        box.addView(card, Ui.lp(-1, -2, Ui.dp(this, 12)));
    }

    private boolean isAssistant() {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                android.app.role.RoleManager rm = getSystemService(android.app.role.RoleManager.class);
                if (rm != null && rm.isRoleAvailable(android.app.role.RoleManager.ROLE_ASSISTANT)) {
                    return rm.isRoleHeld(android.app.role.RoleManager.ROLE_ASSISTANT);
                }
            }
            String a = Settings.Secure.getString(getContentResolver(), "assistant");
            return a != null && a.startsWith(getPackageName() + "/");
        } catch (Exception e) {
            return false;
        }
    }

    private void openAssistantSettings() {
        if (open(new Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))) return;
        if (open(new Intent("android.settings.MANAGE_DEFAULT_APPS_SETTINGS"))) return;
        open(new Intent(Settings.ACTION_SETTINGS));
    }

    private boolean hasPerms() {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean accessibilityOn() {
        String s = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (s == null) return false;
        ComponentName me = new ComponentName(this, KeyService.class);
        for (String part : s.split(":")) {
            ComponentName c = ComponentName.unflattenFromString(part);
            if (me.equals(c)) return true;
        }
        return false;
    }

    private boolean batteryFree() {
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
    }

    private void openXiaomiPerms() {
        Intent i = new Intent("miui.intent.action.APP_PERM_EDITOR");
        i.setClassName("com.miui.securitycenter",
                "com.miui.permcenter.permissions.PermissionsEditorActivity");
        i.putExtra("extra_pkgname", getPackageName());
        if (open(i)) return;
        Intent i2 = new Intent("miui.intent.action.APP_PERM_EDITOR");
        i2.putExtra("extra_pkgname", getPackageName());
        if (open(i2)) return;
        open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + getPackageName())));
    }

    private boolean open(Intent i) {
        try {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        render();
    }
}
