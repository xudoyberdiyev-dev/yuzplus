package uz.yuzplus.inventory;

import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.shared.feature.Feature;
import uz.yuzplus.shared.feature.Features;

/**
 * MK1: kirimdagi markirovka kodlari reyestri — boshqa modullar uchun ochiq API (sales: markirovka skanerlash). Reyestr qoldiq
 * jurnali emas: qoldiqqa tegmaydi. Standart — ogohlantirish rejimi: kod reyestrda boʻlmasa ham hech narsa toʻxtamaydi.
 *
 * <p>Holatlar: {@link Status}. Har oʻzgarish {@code marking_code_event} ga yoziladi (faqat qoʻshiladi), chaqiruvchining
 * tranzaksiyasida.
 */
@Service
public class MarkingCodes {

    /** Kod holati (SPEC MK1): Omborda → Zaxirada → Chiqdi (mijozga / zaxira kodlarga) → Qaytdi. */
    public enum Status { IN_STOCK, RESERVED, SHIPPED_CUSTOMER, SHIPPED_RESERVE, RETURNED }

    /**
     * Markirovkadagi skanerlash natijasi: SHIPPED — kod reyestrda, holati «Mijozga chiqdi»; NOT_IN_REGISTRY — kod reyestrda yoʻq,
     * mahsulot esa shu filialda kod bilan kuzatiladi (ogohlantirish); UNTRACKED — kalit oʻchiq yoki mahsulotning kodlari umuman
     * kiritilmagan («kodsiz qoldiq» — ogohlantirish yoʻq).
     */
    public enum ScanOutcome { SHIPPED, NOT_IN_REGISTRY, UNTRACKED }

    /** Jurnaldagi hujjat turi: markirovka (buyurtma). */
    public static final String DOC_ORDER = "SALES_ORDER";

    private final JdbcClient jdbc;
    private final Features features;

    public MarkingCodes(JdbcClient jdbc, Features features) {
        this.jdbc = jdbc;
        this.features = features;
    }

    private record Row(long id, String status, Long orderId) {}

    private Optional<Row> lock(String gtin, String serial) {
        return jdbc.sql("SELECT id, status, order_id FROM marking_code WHERE gtin = :g AND serial = :s FOR UPDATE")
                .param("g", gtin).param("s", serial)
                .query((rs, n) -> new Row(rs.getLong("id"), rs.getString("status"), rs.getObject("order_id", Long.class)))
                .optional();
    }

    /**
     * Buyurtma markirovkasida dona kodi qabul qilindi (chaqiruvchi tranzaksiyasida). Kod reyestrda boʻlsa — «Mijozga chiqdi»
     * (buyurtma bogʻlanadi); boʻlmasa — faqat natija qaytadi, hech narsa toʻxtamaydi.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public ScanOutcome shippedToCustomer(long branchId, long productId, String gtin, String serial, long orderId, String orderNumber,
            long employeeId) {
        Optional<Row> row = lock(gtin, serial);
        if (row.isEmpty()) {
            if (!features.isOn(Feature.NEW_FEATURES)) {
                return ScanOutcome.UNTRACKED;
            }
            boolean tracked = jdbc.sql("SELECT EXISTS (SELECT 1 FROM marking_code WHERE branch_id = :b AND product_id = :p)")
                    .param("b", branchId).param("p", productId).query(Boolean.class).single();
            return tracked ? ScanOutcome.NOT_IN_REGISTRY : ScanOutcome.UNTRACKED;
        }
        Row r = row.get();
        if (!(Status.SHIPPED_CUSTOMER.name().equals(r.status()) && Long.valueOf(orderId).equals(r.orderId()))) {
            move(r, Status.SHIPPED_CUSTOMER, orderId, DOC_ORDER, orderId, orderNumber, employeeId);
        }
        return ScanOutcome.SHIPPED;
    }

    /**
     * Markirovkada qabul qilingan kod olib tashlandi (yakunlashdan oldin): shu buyurtmaga chiqqan kod omborga qaytadi. Kod boshqa
     * buyurtmaga bogʻlangan yoki reyestrda yoʻq boʻlsa — hech narsa.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void unshipped(String gtin, String serial, long orderId, String orderNumber, long employeeId) {
        lock(gtin, serial)
                .filter(r -> Status.SHIPPED_CUSTOMER.name().equals(r.status()) && Long.valueOf(orderId).equals(r.orderId()))
                .ifPresent(r -> move(r, Status.IN_STOCK, null, DOC_ORDER, orderId, orderNumber, employeeId));
    }

    private void move(Row r, Status to, Long orderId, String docType, long docId, String docNumber, long employeeId) {
        jdbc.sql("UPDATE marking_code SET status = :st, order_id = :o, updated_at = now(), version = version + 1 WHERE id = :id")
                .param("st", to.name()).param("o", orderId).param("id", r.id()).update();
        jdbc.sql("""
                INSERT INTO marking_code_event (code_id, from_status, to_status, doc_type, doc_id, doc_number, employee_id)
                VALUES (:c, :f, :t, :dt, :d, :dn, :e)""")
                .param("c", r.id()).param("f", r.status()).param("t", to.name()).param("dt", docType).param("d", docId)
                .param("dn", docNumber).param("e", employeeId).update();
    }
}
