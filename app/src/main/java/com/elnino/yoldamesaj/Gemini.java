package com.elnino.yoldamesaj;

import android.os.Handler;
import android.os.Looper;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;

/**
 * Google Gemini yapay zekâsı ile ses tanıma. Gürültülü kayıtta bile konuşmayı anlar,
 * rehberden doğru kişiyi seçer ve yazım/noktalamayı düzeltir.
 */
final class Gemini {

    interface Callback {
        void onResult(JSONObject json);
        void onError(String msg);
    }

    // önce en yeni, olmazsa bir önceki model
    // hızlı modeller (uzun "düşünme" yapmazlar): 1-3 saniyede cevap
    private static final String[] MODELS = {"gemini-3.1-flash-lite", "gemini-2.5-flash-lite", "gemini-2.5-flash"};

    private Gemini() { }

    /** Sen konuşurken sunucuyla bağlantıyı önceden kur (kayıt bitince zaman kazanılır). */
    static void warmup() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    HttpURLConnection c = (HttpURLConnection) new URL(
                            "https://generativelanguage.googleapis.com/v1beta/models?pageSize=1").openConnection();
                    c.setConnectTimeout(5000);
                    c.setReadTimeout(5000);
                    c.getResponseCode();
                    read(c.getErrorStream() != null ? c.getErrorStream() : c.getInputStream());
                } catch (Exception ignored) { }
            }
        }, "isinma").start();
    }

    static String cmdPrompt(List<String> names) {
        StringBuilder b = new StringBuilder();
        b.append("Bu ses kaydında araç kullanan biri Türkçe olarak WhatsApp mesajı göndermek istiyor. ")
                .append("Kayıt araç içinde, gürültülü olabilir. Konuşma genelde şöyledir: ")
                .append("\"<kişi>'e mesaj gönder, <mesaj>\" (örnek: \"Aşkıma mesaj gönder beş dakikaya oradayım\"). ")
                .append("Mesaj kısmı olmayabilir.\n\nRehberdeki kişiler (her satırda bir isim):\n");
        for (String n : names) b.append(n).append('\n');
        b.append("\nGörevler:\n")
                .append("1) Söyleneni olduğu gibi yazıya dök (\"yazi\").\n")
                .append("2) Kimden bahsedildiğini YUKARIDAKİ LİSTEDEN seç (\"kisi\"). Söylenen isim ek almış olabilir ")
                .append("(aşkıma → Aşkım, Furkan'a → Furkan, anneme → Annem). Ses tam net olmayabilir: benzer ")
                .append("sesli en mantıklı kişiyi seç. Listedeki ismi birebir aynı yaz. Hiç uygun kişi yoksa boş bırak.\n")
                .append("3) Emin değilsen en olası en fazla 4 kişiyi \"adaylar\" listesine yaz (listedeki adıyla).\n")
                .append("4) Mesaj kısmını ayır (\"mesaj\"): Türkçe yazım ve noktalamayı düzelt, anlamı değiştirme, ")
                .append("kendinden bir şey ekleme. Mesaj yoksa boş bırak.\n")
                .append("Sadece JSON döndür: {\"yazi\":\"\",\"kisi\":\"\",\"adaylar\":[],\"mesaj\":\"\"}");
        return b.toString();
    }

    static String msgPrompt(String to) {
        return "Bu ses kaydında araç kullanan biri, " + to + " adlı kişiye gönderilecek Türkçe bir WhatsApp "
                + "mesajını söylüyor. Kayıt araç içinde, gürültülü olabilir. Söyleneni yazıya dök; Türkçe yazım ve "
                + "noktalamayı düzelt; anlamı değiştirme, kendinden bir şey ekleme. Bazı kelimeler net "
                + "duyulmadıysa cümlenin anlamına göre en mantıklı kelimeyi seç. Başka türlü de duyulmuş "
                + "olabilecekse en fazla 2 farklı okumayı \"alternatifler\" listesine yaz.\n"
                + "Sadece JSON döndür: {\"mesaj\":\"\",\"alternatifler\":[]}";
    }

    static void ask(final String key, final String prompt, final byte[] wav, final Callback cb) {
        final Handler main = new Handler(Looper.getMainLooper());
        new Thread(new Runnable() {
            @Override
            public void run() {
                String lastErr = "bilinmeyen hata";
                for (String model : MODELS) {
                    try {
                        long t0 = System.currentTimeMillis();
                        final JSONObject res = call(key, model, prompt, wav);
                        res.put("_model", model);
                        res.put("_sn", (System.currentTimeMillis() - t0) / 100 / 10.0);
                        main.post(new Runnable() { @Override public void run() { cb.onResult(res); } });
                        return;
                    } catch (Exception e) {
                        lastErr = model + ": " + e.getMessage();
                        if (lastErr != null && (lastErr.contains("API key") || lastErr.contains("401")
                                || lastErr.contains("403"))) break; // anahtar hatası: diğer model de olmaz
                    }
                }
                final String err = lastErr;
                main.post(new Runnable() { @Override public void run() { cb.onError(err); } });
            }
        }, "gemini").start();
    }

    private static JSONObject call(String key, String model, String prompt, byte[] wav) throws Exception {
        URL url = new URL("https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent");
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(12000);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        c.setRequestProperty("x-goog-api-key", key);

        JSONObject audio = new JSONObject();
        audio.put("mime_type", "audio/wav");
        audio.put("data", Base64.encodeToString(wav, Base64.NO_WRAP));
        JSONArray parts = new JSONArray();
        parts.put(new JSONObject().put("text", prompt));
        parts.put(new JSONObject().put("inline_data", audio));
        JSONObject body = new JSONObject();
        body.put("contents", new JSONArray().put(new JSONObject().put("role", "user").put("parts", parts)));
        body.put("generationConfig", new JSONObject()
                .put("temperature", 0)
                .put("responseMimeType", "application/json"));

        OutputStream os = c.getOutputStream();
        os.write(body.toString().getBytes("UTF-8"));
        os.close();

        int code = c.getResponseCode();
        InputStream is = code >= 200 && code < 300 ? c.getInputStream() : c.getErrorStream();
        String txt = read(is);
        c.disconnect();
        if (code < 200 || code >= 300) {
            String msg = txt;
            try { msg = new JSONObject(txt).getJSONObject("error").optString("message", txt); } catch (Exception ignored) { }
            throw new Exception(code + ": " + msg);
        }
        JSONObject r = new JSONObject(txt);
        String out = r.getJSONArray("candidates").getJSONObject(0).getJSONObject("content")
                .getJSONArray("parts").getJSONObject(0).getString("text").trim();
        if (out.startsWith("```")) {
            out = out.replaceAll("^```[a-zA-Z]*\\s*", "").replaceAll("```\\s*$", "");
        }
        return new JSONObject(out);
    }

    private static String read(InputStream is) throws Exception {
        if (is == null) return "";
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) b.write(buf, 0, n);
        is.close();
        return b.toString("UTF-8");
    }
}
