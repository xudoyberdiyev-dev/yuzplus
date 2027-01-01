package uz.yuzplus.catalog.counterparty;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Kredit limiti importda qoldiq/qarz fayli bilan bir xil tahlil qilinadi (sinovchi: «1.250.000,50» rad etilardi). */
class CounterpartyImportLimitTest {

    @Test
    void sameParserAsOpeningImport() {
        assertThat(CounterpartyImport.creditLimit("1.250.000,50")).isEqualTo("1250000.50");
        assertThat(CounterpartyImport.creditLimit("1 250 000,50")).isEqualTo("1250000.50");
        assertThat(CounterpartyImport.creditLimit("1\u00a0250\u00a0000,50")).isEqualTo("1250000.50");
        assertThat(CounterpartyImport.creditLimit("1,250,000.50")).isEqualTo("1250000.50");
        assertThat(CounterpartyImport.creditLimit("5 000 000")).isEqualTo("5000000.00");
        assertThat(CounterpartyImport.creditLimit("0")).isEqualTo("0.00");
        assertThat(CounterpartyImport.creditLimit("9999999999999999,99")).isEqualTo("9999999999999999.99");
    }

    @Test
    void rejectsNegativeFractionAndGarbage() {
        assertThat(CounterpartyImport.creditLimit("-5")).isNull();
        assertThat(CounterpartyImport.creditLimit("(5)")).isNull();
        assertThat(CounterpartyImport.creditLimit("12,345")).isEqualTo("12345.00"); // minglar ajratkichi
        assertThat(CounterpartyImport.creditLimit("12,3456")).isNull(); // 4 kasr xonasi
        assertThat(CounterpartyImport.creditLimit("1.5.0")).isNull();
        assertThat(CounterpartyImport.creditLimit("abc")).isNull();
        assertThat(CounterpartyImport.creditLimit("12345678901234567")).isNull();
    }
}
