package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import uz.yuzplus.shared.pdf.PdfDocument;

/** SA6-6b keyin: eʼlon qilingan versiya PDF keshi — takror yasalmaydi, matn/til oʻzgarsa — yangi, oʻlcham cheklangan (LRU). */
class LegalPdfCacheTest {

    private final AtomicInteger renders = new AtomicInteger();

    private PdfDocument pdf(int size) {
        renders.incrementAndGet();
        return new PdfDocument("oferta-2.2", new byte[size]);
    }

    @Test
    void sameVersionRenderedOnce() {
        LegalPdfCache cache = new LegalPdfCache();
        PdfDocument a = cache.get(1, "uz-Latn", () -> pdf(10), "OFFER", "2.2", "matn");
        PdfDocument b = cache.get(1, "uz-Latn", () -> pdf(10), "OFFER", "2.2", "matn");
        assertThat(b).isSameAs(a);
        assertThat(renders).hasValue(1);
        assertThat(cache.size()).isOne();
        assertThat(cache.bytes()).isEqualTo(10);
    }

    @Test
    void otherLocaleOrTextIsRenderedAgain() {
        LegalPdfCache cache = new LegalPdfCache();
        cache.get(1, "uz-Latn", () -> pdf(10), "OFFER", "2.2", "matn");
        cache.get(1, "ru", () -> pdf(10), "OFFER", "2.2", "matn");
        cache.get(1, "uz-Latn", () -> pdf(10), "OFFER", "2.2", "boshqa matn");
        cache.get(2, "uz-Latn", () -> pdf(10), "OFFER", "2.2", "matn");
        assertThat(renders).hasValue(4);
        // qismlar chegarasi aralashmaydi: «ab»+«c» ≠ «a»+«bc»; null ≠ «»
        assertThat(LegalPdfCache.hash("ab", "c")).isNotEqualTo(LegalPdfCache.hash("a", "bc"));
        assertThat(LegalPdfCache.hash((String) null)).isNotEqualTo(LegalPdfCache.hash(""));
    }

    @Test
    void boundedLeastRecentlyUsedFirst() {
        LegalPdfCache cache = new LegalPdfCache();
        for (int i = 0; i < LegalPdfCache.MAX_ENTRIES; i++) {
            cache.get(i, "uz-Latn", () -> pdf(1), "v");
        }
        cache.get(0, "uz-Latn", () -> pdf(1), "v"); // 0 — yaqinda ishlatilgan, chiqarilmaydi
        assertThat(renders).hasValue(LegalPdfCache.MAX_ENTRIES);
        cache.get(1000, "uz-Latn", () -> pdf(1), "v");
        assertThat(cache.size()).isEqualTo(LegalPdfCache.MAX_ENTRIES);
        cache.get(0, "uz-Latn", () -> pdf(1), "v");
        assertThat(renders).hasValue(LegalPdfCache.MAX_ENTRIES + 1);
        cache.get(1, "uz-Latn", () -> pdf(1), "v"); // eng eskisi (1) chiqarilgan edi
        assertThat(renders).hasValue(LegalPdfCache.MAX_ENTRIES + 2);
    }

    @Test
    void byteBudgetAndHugePdfNotCached() {
        LegalPdfCache cache = new LegalPdfCache();
        cache.get(1, "uz-Latn", () -> pdf(LegalPdfCache.MAX_ONE + 1), "v");
        assertThat(cache.size()).isZero();
        int big = LegalPdfCache.MAX_ONE;
        int fits = (int) (LegalPdfCache.MAX_BYTES / big);
        for (int i = 0; i < fits + 2; i++) {
            cache.get(10 + i, "uz-Latn", () -> pdf(big), "v");
        }
        assertThat(cache.bytes()).isLessThanOrEqualTo(LegalPdfCache.MAX_BYTES);
        assertThat(cache.size()).isEqualTo(fits);
    }
}
