package uz.yuzplus.sales.order;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Buyurtma markirovkasi: skanerlangan partiya yigʻilgan partiyaga solishtirish kaliti bilan mos keladi. */
class OrderMarkingBatchTest {

    @Test
    void matchesByBatchKeyAndBonusSuffix() {
        assertThat(OrderMarking.sameBatch("AB-123", " ab-123 ")).isTrue();
        // kirill oʻxshash harflar, uzilmaydigan tire, koʻrinmas belgi va boʻsh joy
        assertThat(OrderMarking.sameBatch("\u0410\u0412 123", "AB123")).isTrue();
        assertThat(OrderMarking.sameBatch("AB\u2011123", "A\u200BB-123")).isTrue();
        // bonus partiya: qoʻshimchali va qoʻshimchasiz
        assertThat(OrderMarking.sameBatch("AB-123-B", "AB-123")).isTrue();
        assertThat(OrderMarking.sameBatch("AB-123 \u2013\u0412", "ab-123")).isTrue();
        assertThat(OrderMarking.sameBatch("AB-123-B", "AB-123-B")).isTrue();
    }

    @Test
    void rejectsOtherBatches() {
        assertThat(OrderMarking.sameBatch("AB-123", "AB-123-B")).isFalse();
        assertThat(OrderMarking.sameBatch("AB-123", "AB-124")).isFalse();
        assertThat(OrderMarking.sameBatch("-B", "\u200B")).isFalse();
        assertThat(OrderMarking.sameBatch("AB-123", null)).isFalse();
        assertThat(OrderMarking.sameBatch(null, "AB-123")).isFalse();
    }
}
