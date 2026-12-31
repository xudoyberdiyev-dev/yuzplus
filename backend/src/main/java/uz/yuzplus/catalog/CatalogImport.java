package uz.yuzplus.catalog;

import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import uz.yuzplus.catalog.counterparty.CounterpartyImport;
import uz.yuzplus.catalog.product.ProductImport;
import uz.yuzplus.catalog.product.ProductImport.ImportRowInput;

/**
 * Katalog importi — boshqa modullar uchun ochiq (KOʻCH, koʻchish ustasi). Mavjud import ustalarining qoidalari bilan
 * (tekshirish, dublikat, majburiy maydonlar) qatorlarni CHAQIRUVCHINING tranzaksiyasida yaratadi: xato qatorlar oʻtkazib
 * yuboriladi, mavjud kartalarga tegilmaydi. Ruxsatlar — chaqiruvchida.
 */
@Service
public class CatalogImport {

    /** Bitta qator: raqami (sarlavhadan keyin, 1 dan) va maydon → qiymat (maydon kalitlari — import ustasi bilan bir xil). */
    public record Row(int row, Map<String, String> values) {}

    /** Qator izohi: {@code tone} — ERROR / WARN, {@code key} — frontend tarjima kaliti, {@code params} — oʻrinbosarlar. */
    public record Issue(int row, String tone, String key, Map<String, String> params) {}

    /** {@code createdCodes} — mahsulot: qator raqami → berilgan 100+ kodi (fayldagi eski kod 8 xonali boʻlmasa yoki band boʻlsa — boshqa). */
    public record Outcome(int ok, int warn, int error, int created, List<Issue> issues, Map<Integer, String> createdCodes) {}

    /** Bir varaqdan qabul qilinadigan qatorlar chegarasi — tekshirish va qoʻllashda bir xil. */
    public static final int MAX_PRODUCTS = ProductImport.MAX_ROWS;

    public static final int MAX_COUNTERPARTIES = CounterpartyImport.MAX_ROWS;

    private final ProductImport products;
    private final CounterpartyImport counterparties;

    CatalogImport(ProductImport products, CounterpartyImport counterparties) {
        this.products = products;
        this.counterparties = counterparties;
    }

    /** Mahsulot shablonidagi «ha / yoʻq» katagi (nazoratdagi, markirovkali …) — import ustasi bilan bir xil oʻqiladi. */
    public static boolean yes(String value) {
        return ProductImport.yes(value);
    }

    /** Shtrix-kod formati (EAN-13/EAN-8 nazorat raqami bilan, boshqalari 4–50 belgi) — mahsulot importidagi qoida bilan bir xil. */
    public static boolean barcodeOk(String barcode) {
        return ProductImport.barcodeOk(barcode);
    }

    public Outcome products(List<Row> rows) {
        return outcome(products.applyRows(inputs(rows)));
    }

    public Outcome counterparties(boolean supplier, List<Row> rows) {
        return outcome(counterparties.applyRows(supplier, inputs(rows)));
    }

    /** Yaratmasdan tekshirish: ERROR qatorlar — qoʻllashda oʻtkazib yuboriladiganlar. */
    public Outcome checkProducts(List<Row> rows) {
        return outcome(products.checkRows(inputs(rows)));
    }

    public Outcome checkCounterparties(boolean supplier, List<Row> rows) {
        return outcome(counterparties.checkRows(supplier, inputs(rows)));
    }

    private static List<ImportRowInput> inputs(List<Row> rows) {
        return rows.stream().map(r -> new ImportRowInput(r.row(), r.values())).toList();
    }

    private static Outcome outcome(ProductImport.Outcome o) {
        List<Issue> issues = o.messages().stream()
                .map(m -> new Issue(m.row(), m.message().tone().name(), m.message().key(), m.message().params()))
                .toList();
        return new Outcome(o.ok(), o.warn(), o.error(), o.created(), issues, o.createdCodes());
    }
}
