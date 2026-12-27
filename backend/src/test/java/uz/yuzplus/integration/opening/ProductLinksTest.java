package uz.yuzplus.integration.opening;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import uz.yuzplus.integration.opening.ProductLinks.Card;
import uz.yuzplus.integration.opening.ProductLinks.Source;

/** KOʻCH: fayldagi mahsulot qatori → mahsulot; oʻtkazib yuborilgan qator begona mahsulotga bogʻlanmaydi. */
class ProductLinksTest {

    private static Source row(int row, String code, String name, String maker, String barcode, Long id) {
        return new Source("Mahsulotlar", row, code, name, maker, barcode.isEmpty() ? List.of() : List.of(barcode), id, id == null ? "sabab" : "", false);
    }

    @Test
    void failedRowIsFailedByCodeBarcodeAndName() {
        ProductLinks l = ProductLinks.of(List.of(row(2, "1", "Analgin", "A", "b1", null)), Map.of(), List.of(new Card(5, "Analgin", "B")));
        assertThat(l.code("1").failed().row()).isEqualTo(2);
        assertThat(l.barcode("b1").failed()).isNotNull();
        assertThat(l.name("analgin").failed()).isNotNull();
        assertThat(l.code("2")).isNull();
    }

    @Test
    void sameCodeOnCreatedAndFailedRowIsAmbiguous() {
        ProductLinks l = ProductLinks.of(List.of(row(2, "1", "X", "A", "b1", 10L), row(3, "1", "Y", "A", "b2", null)), Map.of(), List.of());
        assertThat(l.code("1").ambiguous()).isTrue();
        assertThat(l.barcode("b1").id()).isEqualTo(10L);
        assertThat(l.barcode("b2").failed()).isNotNull();
    }

    @Test
    void repeatedUploadIsRecognisedOnlyWithSameName() {
        Map<String, Card> db = Map.of("b1", new Card(7, "Analgin 500", "A"), "b2", new Card(8, "Boshqa", "A"));
        List<Card> cards = List.copyOf(db.values());
        ProductLinks l = ProductLinks.of(List.of(row(2, "1", "ANALGIN 500", "A", "b1", null), row(3, "2", "Analgin 600", "A", "b2", null),
                row(4, "3", "Boshqa", "a", "", null)), db, cards);
        assertThat(l.code("1").id()).isEqualTo(7L);
        assertThat(l.code("2").failed()).isNotNull();
        assertThat(l.barcode("b2").failed()).isNotNull();
        assertThat(l.code("3").id()).isEqualTo(8L);
    }

    @Test
    void duplicateBarcodeRowDoesNotTakeAwayTheRealOwner() {
        ProductLinks l = ProductLinks.of(List.of(row(2, "1", "X", "A", "b1", 10L), row(3, "2", "Z", "A", "b1", null)), Map.of(), List.of());
        assertThat(l.barcode("b1").id()).isEqualTo(10L);
        assertThat(l.code("2").failed()).isNotNull();
    }

    /** Nom bazadagi dublikat qoidasi bilan (product_norm_name): «500 mg» = «500mg», kirill «а/о» = lotin. */
    @Test
    void skippedRowIsRecognisedByDatabaseNameRule() {
        List<Card> cards = List.of(new Card(7, "Analgin 500 mg", "A"), new Card(8, "Paracetamol", "A"));
        ProductLinks l = ProductLinks.of(List.of(row(2, "1", "Analgin 500mg", "A", "", null), row(3, "2", "Pаrаcеtаmоl", "A", "", null)),
                Map.of(), cards);
        assertThat(l.code("1").id()).isEqualTo(7L);
        assertThat(l.code("2").id()).isEqualTo(8L);
        assertThat(OpeningImportSheets.normName("Цитрамон №10")).isEqualTo(OpeningImportSheets.normName("Цитрамон N 10"));
    }
}
