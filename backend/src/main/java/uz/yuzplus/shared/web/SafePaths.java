package uz.yuzplus.shared.web;

import java.util.regex.Pattern;

/**
 * Logga va xato jurnaliga yoziladigan soʻrov yoʻli: bir martalik havola qiymati (taklif / parol tiklash) va sirli soʻrov
 * parametrlari ({@code token}, {@code secret}, {@code signature}, {@code key} …) {@code REDACTED} bilan almashtiriladi, qolgani
 * oʻzgarmaydi.
 *
 * <p>Qoida {@code deploy/Caddyfile} dagi {@code request>uri regexp} bilan AYNAN bir xil (test tekshiradi): Caddy (Go RE2) va Java
 * {@code java.util.regex} ikkalasi ham shu ifodani bir xil tushunadi; almashtirish Go'da {@code ${1}${2}REDACTED}, Java'da
 * {@code $1$2REDACTED} (moslashmagan guruh — boʻsh satr).
 */
public final class SafePaths {

    /**
     * Caddyfile {@code request>uri regexp} ifodasi.
     *
     * <p>Kalit soʻz parametr nomining OXIRIDA boʻlsa yetarli ({@code api_key}, {@code X-Amz-Credential}). {@code key} va
     * {@code ticket} ataylab keng: {@code monkey=}, {@code sort_key=}, {@code ticket=} kabi oddiy parametrlar ham maskalanadi —
     * bu faqat log yozuviga taʼsir qiladi (soʻrovning oʻzi oʻzgarmaydi), sir oqib chiqqandan koʻra ortiqcha yashirgan maʼqul.
     *
     * <p>Qavsli nomlar ({@code filter[token]=}, {@code a[b][api_key][]=}) va ularning kodlangan shakli ({@code filter%5Btoken%5D=})
     * ham maskalanadi. Ifodada {@code #} va boʻsh joy yoʻq (Caddyfile izoh/token chegarasi); {@code \[ \]} — Go RE2 va Java'da
     * bir xil maʼnoli escape.
     */
    public static final String URI_REGEX = "(/(?:invite|reset)/)[^/?]+"
            + "|(?i:([?&][a-z0-9_.%\\[\\]-]*(?:token|secret|signature|sig|password|otp|ticket|key|credential)(?:[\\[\\]]|%5[bd])*=))[^&]*";

    /** Caddyfile dagi almashtirish (Go sintaksisi). */
    public static final String URI_REPLACEMENT_GO = "${1}${2}REDACTED";

    private static final Pattern URI = Pattern.compile(URI_REGEX);

    private SafePaths() {}

    public static String safeUri(String uri) {
        if (uri == null) {
            return null;
        }
        return URI.matcher(uri).replaceAll("$1$2REDACTED");
    }

    /** Marshrutdagi oddiy (literal) segment: kichik lotin harflari, nuqta, chiziqcha — 40 belgigacha. */
    private static final Pattern LITERAL_SEGMENT = Pattern.compile("[a-z][a-z.-]{0,39}");

    /**
     * Xato jurnali uchun yoʻl ANDOZASI: soʻrov qismi ({@code ?…}, {@code #…}) va segment parametrlari ({@code ;jsessionid=…})
     * olib tashlanadi; marshrut literaliga oʻxshamagan har bir segment (raqam, UUID, token, hujjat raqami, kodlangan matn,
     * katta harf yoki 40 belgidan uzun) {@code {id}} ga almashtiriladi. Natijada yoʻlda sir yoki shaxsiy maʼlumot qolmaydi va
     * bir xil marshrutdagi xatolar bitta andozaga birlashadi: {@code /api/orders/123/lines} → {@code /api/orders/{id}/lines}.
     */
    public static String pathTemplate(String uri) {
        if (uri == null) {
            return null;
        }
        String path = safeUri(uri); // bir martalik havola qiymati literalga oʻxshasa ham (kichik harfli token) — REDACTED → {id}
        int cut = indexOfAny(path, '?', '#');
        if (cut >= 0) {
            path = path.substring(0, cut);
        }
        String[] segments = path.split("/", -1);
        StringBuilder sb = new StringBuilder(path.length());
        for (int i = 0; i < segments.length; i++) {
            if (i > 0) {
                sb.append('/');
            }
            String seg = segments[i];
            int semi = seg.indexOf(';');
            if (semi >= 0) {
                seg = seg.substring(0, semi);
            }
            sb.append(seg.isEmpty() || LITERAL_SEGMENT.matcher(seg).matches() ? seg : "{id}");
        }
        return sb.toString();
    }

    private static int indexOfAny(String s, char a, char b) {
        int i = s.indexOf(a);
        int j = s.indexOf(b);
        return i < 0 ? j : j < 0 ? i : Math.min(i, j);
    }
}
