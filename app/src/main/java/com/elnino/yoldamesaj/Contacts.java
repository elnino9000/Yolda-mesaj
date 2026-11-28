package com.elnino.yoldamesaj;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.provider.ContactsContract;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Rehberden söylenen isme en uygun kişiyi bulur. */
final class Contacts {

    static final class Person {
        final long id;
        final String name;
        String phone;      // WhatsApp için ülke kodlu, sadece rakam: 905xxxxxxxxx
        boolean onWhatsApp;
        double score;

        Person(long id, String name) { this.id = id; this.name = name; }
    }

    private static final Locale TR = new Locale("tr", "TR");

    private Contacts() { }

    /** Rehberdeki telefonu olan herkes. WhatsApp'ı olanların numarası WhatsApp kaydından alınır. */
    static List<Person> load(Context c) {
        Map<Long, Person> map = new HashMap<Long, Person>();
        ContentResolver r = c.getContentResolver();

        // 1) WhatsApp hesabı olan kişiler (en doğru numara)
        Cursor w = null;
        try {
            w = r.query(ContactsContract.Data.CONTENT_URI,
                    new String[]{ContactsContract.Data.CONTACT_ID,
                            ContactsContract.Data.DISPLAY_NAME, ContactsContract.Data.DATA1},
                    ContactsContract.Data.MIMETYPE + "=?",
                    new String[]{"vnd.android.cursor.item/vnd.com.whatsapp.profile"}, null);
            while (w != null && w.moveToNext()) {
                long id = w.getLong(0);
                String name = w.getString(1);
                String jid = w.getString(2);
                if (name == null || jid == null) continue;
                String num = jid.contains("@") ? jid.substring(0, jid.indexOf('@')) : jid;
                num = num.replaceAll("[^0-9]", "");
                if (num.isEmpty()) continue;
                Person p = map.get(id);
                if (p == null) { p = new Person(id, name); map.put(id, p); }
                if (!p.onWhatsApp) { p.phone = num; p.onWhatsApp = true; }
            }
        } catch (Exception ignored) {
        } finally {
            if (w != null) w.close();
        }

        // 2) Diğer telefon numaraları
        Cursor q = null;
        try {
            q = r.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    new String[]{ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                            ContactsContract.CommonDataKinds.Phone.NUMBER,
                            ContactsContract.CommonDataKinds.Phone.IS_SUPER_PRIMARY},
                    null, null, null);
            while (q != null && q.moveToNext()) {
                long id = q.getLong(0);
                String name = q.getString(1);
                String num = normalize(q.getString(2));
                if (name == null || num == null) continue;
                Person p = map.get(id);
                if (p == null) { p = new Person(id, name); map.put(id, p); }
                if (p.phone == null || (!p.onWhatsApp && q.getInt(3) != 0)) p.phone = num;
            }
        } catch (Exception ignored) {
        } finally {
            if (q != null) q.close();
        }
        return new ArrayList<Person>(map.values());
    }

    /** Türkiye numaralarını 90 ile başlayan biçime çevirir. */
    static String normalize(String raw) {
        if (raw == null) return null;
        boolean plus = raw.trim().startsWith("+");
        String d = raw.replaceAll("[^0-9]", "");
        if (d.isEmpty()) return null;
        if (plus) return d;
        if (d.startsWith("00")) return d.substring(2);
        if (d.startsWith("0") && d.length() == 11) return "90" + d.substring(1);
        if (d.length() == 10 && d.startsWith("5")) return "90" + d;
        return d;
    }

    static String norm(String s) {
        if (s == null) return "";
        String x = s.toLowerCase(TR);
        x = x.replace('â', 'a').replace('î', 'i').replace('û', 'u');
        x = x.replaceAll("[^a-zçğıöşü0-9 ]", " ");
        return x.replaceAll("\\s+", " ").trim();
    }

    /** "aşkıma", "furkan'a", "anneme", "ayşe'ye" gibi hallerden olası yalın isimleri üretir. */
    static List<String> forms(String spoken) {
        List<String> out = new ArrayList<String>();
        String raw = spoken == null ? "" : spoken.toLowerCase(TR).trim();
        // kesme işaretinden sonrasını at: furkan'a -> furkan
        String noApos = raw.replaceAll("['’`][a-zçğıöşü]+", "");
        String n = norm(noApos).replaceAll("[0-9]+", " ").replaceAll("\\s+", " ").trim();
        if (!n.isEmpty()) out.add(n);
        String cut = n.replaceAll(" (a|e|ya|ye|na|ne)$", "").trim();
        if (!cut.isEmpty() && !out.contains(cut)) { out.add(cut); n = cut; }
        String base = norm(raw);
        if (!base.isEmpty() && !out.contains(base)) out.add(base);

        String[] suf = {"ya", "ye", "na", "ne", "a", "e", "ıya", "iye", "yla", "yle", "la", "le"};
        String[] words = n.split(" ");
        if (words.length > 0) {
            String last = words[words.length - 1];
            String prefix = n.substring(0, n.length() - last.length());
            for (String s : suf) {
                if (last.endsWith(s) && last.length() - s.length() >= 2) {
                    String f = (prefix + last.substring(0, last.length() - s.length())).trim();
                    if (!out.contains(f)) out.add(f);
                }
            }
        }
        return out;
    }

    /** Söylenen isme göre kişileri puanlayıp sıralar (en iyi başta). */
    static List<Person> match(List<Person> all, String spoken) { return match(all, spoken, 0.55); }

    static Person byName(List<Person> all, String name) {
        if (name == null) return null;
        String n = norm(name);
        if (n.isEmpty()) return null;
        for (Person p : all) if (norm(p.name).equals(n)) return p;
        return null;
    }

    static List<Person> match(List<Person> all, String spoken, double min) {
        List<String> fs = forms(spoken);
        List<Person> res = new ArrayList<Person>();
        for (Person p : all) {
            String cn = norm(p.name);
            if (cn.isEmpty()) continue;
            double best = 0;
            for (String f : fs) best = Math.max(best, score(cn, f));
            if (p.onWhatsApp) best += 0.03;
            if (best >= min) {
                p.score = best;
                res.add(p);
            }
        }
        Collections.sort(res, new Comparator<Person>() {
            @Override
            public int compare(Person a, Person b) { return Double.compare(b.score, a.score); }
        });
        return res;
    }

    private static double score(String contact, String said) {
        if (said.isEmpty()) return 0;
        if (contact.equals(said)) return 1.0;
        String cs = stripEmoji(contact);
        if (cs.equals(said)) return 0.99;
        // ilk kelime / tam kelime eşleşmesi
        String[] cw = cs.split(" ");
        for (String w : cw) if (w.equals(said)) return 0.92;
        if (cs.startsWith(said + " ")) return 0.9;
        if ((" " + cs + " ").contains(" " + said + " ")) return 0.88;
        // benzerlik
        double sim = similarity(cs, said);
        for (String w : cw) sim = Math.max(sim, similarity(w, said) - 0.04);
        // ses benzerliği: "vaylo" ~ "bay lo", "furkan" ~ "gürkan"
        String ps = phon(said);
        double ph = similarity(phon(cs), ps);
        for (String w : cw) ph = Math.max(ph, similarity(phon(w), ps) - 0.04);
        if (!ps.isEmpty() && phon(cs).equals(ps)) ph = 1.0;
        return Math.max(sim * 0.85, ph * 0.8);
    }

    /** Kulağa benzer harfleri eşitler, boşlukları atar. */
    static String phon(String s) {
        String x = s.replaceAll("[^a-zçğıöşü0-9]", "");
        StringBuilder b = new StringBuilder();
        char last = 0;
        for (int i = 0; i < x.length(); i++) {
            char c = x.charAt(i);
            switch (c) {
                case 'v': case 'w': c = 'b'; break;
                case 'p': c = 'b'; break;
                case 'ğ': case 'h': continue;
                case 'g': case 'q': c = 'k'; break;
                case 'ı': c = 'i'; break;
                case 'ö': c = 'o'; break;
                case 'ü': c = 'u'; break;
                case 'ş': c = 's'; break;
                case 'ç': case 'j': c = 'c'; break;
                case 'd': c = 't'; break;
                case 'z': c = 's'; break;
                case 'y': c = 'i'; break;
                default: break;
            }
            if (c == last) continue;
            b.append(c);
            last = c;
        }
        return b.toString();
    }

    private static String stripEmoji(String s) {
        return s.replaceAll("[^a-zçğıöşü0-9 ]", "").trim();
    }

    private static double similarity(String a, String b) {
        int d = lev(a, b);
        int m = Math.max(a.length(), b.length());
        return m == 0 ? 0 : 1.0 - (double) d / m;
    }

    private static int lev(String a, String b) {
        int[] prev = new int[b.length() + 1];
        int[] cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            int[] t = prev; prev = cur; cur = t;
        }
        return prev[b.length()];
    }
}
