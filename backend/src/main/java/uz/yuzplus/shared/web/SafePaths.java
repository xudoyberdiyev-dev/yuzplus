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
}
