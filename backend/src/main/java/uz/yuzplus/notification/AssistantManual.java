package uz.yuzplus.notification;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * YAI: bizning qoʻllanmalar indeksi ({@code assistant/manual.json}, {@code scripts/build-assistant-manual.py} yasaydi) va kalit soʻz
 * boʻyicha qidiruv. Faqat xodim roliga tegishli parchalar qaytadi — boshqa rol sahifasiga yoʻl koʻrsatilmaydi. Sof klass (Spring’siz).
 */
final class AssistantManual {

    /** Bitta parcha: {@code kind} — page | howto | error | duty; {@code path} — sahifa yoʻli (boʻlmasligi mumkin). */
    record Entry(String id, List<String> roles, String kind, String path, String title, String text) {}

    record Hit(Entry entry, double score) {}

    /** Kuchsiz moslik (bitta umumiy soʻz) javob hisoblanmaydi. */
    static final double MIN_SCORE = 2.0;
    private static final int STEM = 6;
    private static final Pattern SPLIT = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final Pattern APOSTROPHES = Pattern.compile("[ʻʼ'`‘’]");
    private static final Set<String> STOP = Set.of("va", "bu", "u", "men", "meni", "mening", "nima", "nega", "qanday", "qayerda", "qachon",
            "qilib", "qilsam", "qilaman", "qilish", "kerak", "uchun", "bilan", "deb", "degani", "edi", "emas", "bor", "yoq", "ham", "qaysi",
            "dasturda", "dastur", "sahifa", "sahifada", "iltimos", "salom", "mumkin", "boladi", "nimaga", "yoki", "agar", "shu", "bitta",
            "как", "что", "где", "почему", "это", "мне", "или", "для", "нет");
    private static final Map<Character, String> CYR = cyr();
    /** Uzunlari oldin (bir martada eng uzun mos qoʻshimcha kesiladi, keyin yana). */
    private static final List<String> SUFFIXES = List.of("ilmoqda", "lmoqda", "moqda", "ayotgan", "yotgan", "yapti", "iladi", "ilgan",
            "ingiz", "imiz", "aman", "ayman", "adigan", "ladi", "lash", "ning", "ildi", "gan", "adi", "ish", "ing", "lar", "dan", "ni",
            "ga", "da", "sa", "ib", "di", "im", "si");
    private static final Pattern PLACEHOLDER = Pattern.compile("\\[[^\\]]{1,12}\\]");

    private final List<Entry> entries;
    /** Har parcha soʻzlari: [soʻz, oʻzak] juftlari (sarlavha va matn alohida) — qidiruvda qayta hisoblanmaydi. */
    private final List<List<String[]>> titles;
    private final List<List<String[]>> tokens;

    AssistantManual(List<Entry> entries) {
        this(entries, entries);
    }

    /** {@code searchAlso} — har parchaga qoʻshimcha qidiruv matni (tarjimada — asl oʻzbekcha parcha, tartibi bir xil). */
    private AssistantManual(List<Entry> entries, List<Entry> searchAlso) {
        this.entries = List.copyOf(entries);
        List<List<String[]>> t = new ArrayList<>();
        List<List<String[]>> k = new ArrayList<>();
        for (int i = 0; i < this.entries.size(); i++) {
            Entry e = this.entries.get(i);
            Entry o = searchAlso.get(i);
            boolean same = o == e;
            t.add(pairs(same ? e.title() : e.title() + " " + o.title()));
            k.add(pairs(same ? e.title() + " " + e.text() : e.title() + " " + e.text() + " " + o.title() + " " + o.text()));
        }
        this.titles = List.copyOf(t);
        this.tokens = List.copyOf(k);
    }

    /**
     * YAI 2-qism: tarjima qilingan qoʻllanma (masalan, ruscha {@code assistant/manual.ru.json}). Tarjimada id boʻyicha mos parchaning
     * faqat sarlavha va matni almashadi — rol, tur va sahifa yoʻli asl indeksdan (tarjima boshqa rolga parcha qoʻsha olmaydi).
     * Tarjimasi yoʻq parcha oʻzbekcha qoladi; qidiruv ikkala tilda (lotincha savol ham topiladi).
     */
    AssistantManual translated(List<Entry> translations) {
        Map<String, Entry> byId = new java.util.HashMap<>();
        for (Entry t : translations) {
            if (!t.title().isBlank() && !t.text().isBlank()) {
                byId.putIfAbsent(t.id(), t);
            }
        }
        List<Entry> out = new ArrayList<>(entries.size());
        for (Entry e : entries) {
            Entry t = byId.get(e.id());
            out.add(t == null ? e : new Entry(e.id(), e.roles(), e.kind(), e.path(), t.title(), t.text()));
        }
        return new AssistantManual(out, entries);
    }

    /** Tarjima qilingan parchalar soni (asl indeksdan farqli). */
    int translatedCount(AssistantManual base) {
        int n = 0;
        for (int i = 0; i < Math.min(entries.size(), base.entries.size()); i++) {
            if (entries.get(i) != base.entries.get(i)) {
                n++;
            }
        }
        return n;
    }

    int size() {
        return entries.size();
    }

    /** Rolning sahifalari («Sarlavha — /yoʻl») — AI faqat shularga yoʻl koʻrsatadi. */
    List<String> pages(String role) {
        Set<String> out = new LinkedHashSet<>();
        for (Entry e : entries) {
            if ("page".equals(e.kind()) && e.roles().contains(role)) {
                out.add(e.path() == null ? e.title() : e.title() + " — " + e.path());
            }
        }
        return List.copyOf(out);
    }

    /** Joriy sahifa nomi (rol qoʻllanmasidan); topilmasa — yoʻlning oʻzi. */
    String pageName(String role, String path) {
        for (Entry e : entries) {
            if ("page".equals(e.kind()) && e.roles().contains(role) && path.equals(e.path())) {
                return e.title();
            }
        }
        // Topilmasa — yoʻlning oʻzi emas (u tizim koʻrsatmasiga tushadi)
        return "—";
    }

    /** Eng mos {@code limit} ta parcha (faqat shu rol), joriy sahifadagi parcha ustun. Moslik yoʻq — boʻsh roʻyxat. */
    List<Hit> search(String role, String path, String question, int limit) {
        List<String> q = words(PLACEHOLDER.matcher(question == null ? "" : question).replaceAll(" ")).stream().filter(w -> !STOP.contains(w) && w.length() >= 2).distinct().toList();
        if (q.isEmpty()) {
            return List.of();
        }
        List<Hit> hits = new ArrayList<>();
        for (int i = 0; i < entries.size(); i++) {
            Entry e = entries.get(i);
            if (!e.roles().contains(role)) {
                continue;
            }
            double score = 0;
            for (String w : q) {
                String stem = stem(w);
                if (stem.length() < 3) {
                    continue;
                }
                if (titles.get(i).stream().anyMatch(t -> matches(t, w, stem))) {
                    score += 2;
                } else if (tokens.get(i).stream().anyMatch(t -> matches(t, w, stem))) {
                    score += 1;
                }
            }
            if (score > 0 && path != null && path.equals(e.path())) {
                score += 1.5;
            }
            if (score > 0) {
                hits.add(new Hit(e, score));
            }
        }
        hits.sort(Comparator.comparingDouble(Hit::score).reversed());
        return hits.size() > limit ? List.copyOf(hits.subList(0, limit)) : List.copyOf(hits);
    }

    private static List<String[]> pairs(String text) {
        return words(text).stream().distinct().map(w -> new String[] {w, stem(w)}).toList();
    }

    private static boolean matches(String[] token, String word, String stem) {
        if (token[0].equals(word)) {
            return true;
        }
        String t = token[1];
        return t.equals(stem) || (stem.length() >= 4 && t.startsWith(stem)) || (t.length() >= 4 && stem.startsWith(t));
    }

    /** Oʻzbekcha qoʻshimchalar (taxminiy) kesiladi, keyin koʻpi bilan {@value #STEM} harf: «yopaman», «yopish» → «yop». */
    static String stem(String w) {
        String s = w;
        boolean cut = true;
        while (cut) {
            cut = false;
            for (String suf : SUFFIXES) {
                if (s.length() - suf.length() >= 3 && s.endsWith(suf)) {
                    s = s.substring(0, s.length() - suf.length());
                    cut = true;
                    break;
                }
            }
        }
        return s.length() > STEM ? s.substring(0, STEM) : s;
    }

    /** Kichik harf, tutuq belgilarsiz, kirill → lotin (oʻzbekcha taxminiy), soʻzlarga boʻlingan. */
    static List<String> words(String s) {
        String t = Normalizer.normalize(s == null ? "" : s, Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
        t = APOSTROPHES.matcher(t).replaceAll("");
        StringBuilder b = new StringBuilder(t.length());
        for (char c : t.toCharArray()) {
            String r = CYR.get(c);
            b.append(r == null ? String.valueOf(c) : r);
        }
        List<String> out = new ArrayList<>();
        for (String w : SPLIT.split(b)) {
            if (!w.isEmpty()) {
                out.add(w);
            }
        }
        return out;
    }

    private static Map<Character, String> cyr() {
        String[][] p = {{"а", "a"}, {"б", "b"}, {"в", "v"}, {"г", "g"}, {"д", "d"}, {"е", "e"}, {"ё", "yo"}, {"ж", "j"}, {"з", "z"},
            {"и", "i"}, {"й", "y"}, {"к", "k"}, {"л", "l"}, {"м", "m"}, {"н", "n"}, {"о", "o"}, {"п", "p"}, {"р", "r"}, {"с", "s"},
            {"т", "t"}, {"у", "u"}, {"ф", "f"}, {"х", "x"}, {"ц", "s"}, {"ч", "ch"}, {"ш", "sh"}, {"щ", "sh"}, {"ъ", ""}, {"ы", "i"},
            {"ь", ""}, {"э", "e"}, {"ю", "yu"}, {"я", "ya"}, {"ў", "o"}, {"қ", "q"}, {"ғ", "g"}, {"ҳ", "h"}};
        Map<Character, String> m = new java.util.HashMap<>();
        for (String[] x : p) {
            m.put(x[0].charAt(0), x[1]);
        }
        return Map.copyOf(m);
    }
}
