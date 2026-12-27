package uz.yuzplus.identity.company;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;
import uz.yuzplus.shared.pdf.PdfDocument;

/**
 * SA6-6b: eʼlon qilingan hujjat versiyasi PDF keshi (xotirada, LRU). Eʼlon qilingan versiya oʻzgarmaydi (bazada trigger), shuning uchun
 * PDF har soʻrovda qayta yasalmaydi. Kalit — versiya id + til + matn xeshi: matn qandaydir yoʻl bilan oʻzgarsa ham eski PDF berilmaydi.
 * Qoralamalar bu yerga tushmaydi — PDF faqat {@code platform.legal_document} (eʼlon qilinganlar) dan yasaladi.
 *
 * <p>Cheklov: {@link #MAX_ENTRIES} ta yozuv va jami {@link #MAX_BYTES} bayt; {@link #MAX_ONE} dan katta PDF keshlanmaydi. Ilova
 * qayta ishga tushsa — kesh boʻsh (hech narsa yoʻqolmaydi, PDF qayta yasaladi).
 */
final class LegalPdfCache {

    static final int MAX_ENTRIES = 32;
    static final long MAX_BYTES = 16L * 1024 * 1024;
    static final int MAX_ONE = 4 * 1024 * 1024;

    private record Key(long id, String locale, String hash) {}

    private final Map<Key, PdfDocument> entries = new LinkedHashMap<>(16, 0.75f, true);
    private long bytes;

    /** Keshdan yoki {@code render} orqali (keyin keshga). {@code parts} — PDF ga kiradigan barcha matn (xesh uchun). */
    PdfDocument get(long id, String locale, Supplier<PdfDocument> render, String... parts) {
        Key key = new Key(id, locale, hash(parts));
        synchronized (this) {
            PdfDocument hit = entries.get(key);
            if (hit != null) {
                return hit;
            }
        }
        PdfDocument made = render.get(); // qulfdan tashqarida — sekin yasash boshqa soʻrovlarni toʻsmasin
        if (made.body().length > MAX_ONE) {
            return made;
        }
        synchronized (this) {
            PdfDocument old = entries.put(key, made);
            if (old != null) {
                bytes -= old.body().length;
            }
            bytes += made.body().length;
            var it = entries.entrySet().iterator();
            while ((entries.size() > MAX_ENTRIES || bytes > MAX_BYTES) && it.hasNext()) {
                Map.Entry<Key, PdfDocument> eldest = it.next();
                if (eldest.getKey().equals(key)) {
                    continue;
                }
                bytes -= eldest.getValue().body().length;
                it.remove();
            }
        }
        return made;
    }

    synchronized int size() {
        return entries.size();
    }

    synchronized long bytes() {
        return bytes;
    }

    /** SHA-256: har qism uzunligi bilan (qismlar chegarasi aralashmasin); null — alohida belgi. */
    static String hash(String... parts) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (String p : parts) {
                if (p == null) {
                    md.update((byte) 0);
                    continue;
                }
                byte[] b = p.getBytes(StandardCharsets.UTF_8);
                md.update((byte) 1);
                md.update(Integer.toString(b.length).getBytes(StandardCharsets.US_ASCII));
                md.update((byte) ':');
                md.update(b);
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
