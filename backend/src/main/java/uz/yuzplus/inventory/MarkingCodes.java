package uz.yuzplus.inventory;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.shared.feature.Feature;
import uz.yuzplus.shared.feature.Features;
import uz.yuzplus.shared.settings.SettingKey;
import uz.yuzplus.shared.settings.SystemSettings;

/**
 * MK1: kirimdagi markirovka kodlari reyestri — boshqa modullar uchun ochiq API (sales: markirovka skanerlash; purchasing: kirimni
 * bekor qilish). Reyestr qoldiq jurnali emas: qoldiqqa tegmaydi. Standart — ogohlantirish rejimi: kod reyestrda boʻlmasa ham hech
 * narsa toʻxtamaydi.
 *
 * <p>Holatlar: {@link Status}. Har oʻzgarish {@code marking_code_event} ga yoziladi (faqat qoʻshiladi), chaqiruvchining
 * tranzaksiyasida.
 */
@Service
public class MarkingCodes {

    /**
     * Kod holati (SPEC MK1): Omborda → Zaxirada → Chiqdi (mijozga / zaxira kodlarga) → Qaytdi. VOID — bekor qilingan (kirim bekor
     * qilindi yoki kod sabab bilan olib tashlandi): yozuv tarixda qoladi, kod qayta kiritiladi.
     */
    public enum Status { IN_STOCK, RESERVED, SHIPPED_CUSTOMER, SHIPPED_RESERVE, RETURNED, VOID }

    /**
     * Markirovkadagi skanerlash natijasi: SHIPPED — kod reyestrda, holati «Mijozga chiqdi»; NOT_IN_REGISTRY — kod reyestrda yoʻq,
     * mahsulot esa shu filialda kod bilan kuzatiladi (ogohlantirish); UNTRACKED — kalit oʻchiq yoki mahsulotning kodlari umuman
     * kiritilmagan («kodsiz qoldiq» — ogohlantirish yoʻq); MISMATCH — kod reyestrda, lekin boshqa filialniki yoki holati «Omborda» /
     * «Zaxirada» emas (masalan, boshqa buyurtmaga chiqqan) — holat oʻzgarmaydi, alohida ogohlantirish.
     */
    public enum ScanOutcome { SHIPPED, NOT_IN_REGISTRY, UNTRACKED, MISMATCH }

    /** Jurnaldagi hujjat turi: markirovka (buyurtma). */
    public static final String DOC_ORDER = "SALES_ORDER";

    /** Jurnaldagi hujjat turi: kirim. */
    public static final String DOC_RECEIPT = "RECEIPT";

    private final JdbcClient jdbc;
    private final Features features;
    private final SystemSettings settings;

    public MarkingCodes(JdbcClient jdbc, Features features, SystemSettings settings) {
        this.jdbc = jdbc;
        this.features = features;
        this.settings = settings;
    }

    /**
     * MK2 qatʼiy rejim: sozlama «Kirimda yoʻq kod markirovkadan oʻtmaydi» ({@code markingStrictCodes}, standart oʻchiq) va
     * «Yangi imkoniyatlar» kaliti yoqilgan. Oʻchiq — MK1 ogohlantirish rejimi oʻzgarmaydi.
     */
    public boolean strict() {
        return features.isOn(Feature.NEW_FEATURES) && settings.value(SettingKey.markingStrictCodes).signum() > 0;
    }

    /**
     * MK2: qatʼiy rejimda «kodsiz qoldiq» hisobi uchun filial × mahsulot boʻyicha tranzaksiya qulfi (oʻsish tartibida — deadlock
     * yoʻq). Reyestr qatorlari qulfidan OLDIN olinadi: parallel markirovkachilar oxirgi kodsiz donani ikki marta ishlatmaydi.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockUncoded(long branchId, Collection<Long> productIds) {
        for (long p : productIds.stream().distinct().sorted().toList()) {
            jdbc.sql("SELECT pg_advisory_xact_lock(hashtext('marking-uncoded:' || :b || ':' || :p)::bigint # yuzplus_lock_salt())")
                    .param("b", branchId).param("p", p).query((rs, n) -> 1).list();
        }
    }

    /**
     * MK2: kirimdagi kodlar yoki qoldiq oʻzgaradigan yoʻllar (kod qoʻshish / olib tashlash, kirimni bekor qilish) ham markirovkadagi
     * «kodsiz qoldiq» hisobi bilan bir xil qulfni oladi — qatʼiy rejimda parallel skaner eskirgan hisob bilan oʻtib ketmasin.
     * Qatʼiy rejim oʻchiq — hech narsa. Reyestr qatorlari va qoldiq qulflaridan OLDIN chaqiriladi.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockUncodedForReceipt(long receiptId) {
        if (!strict()) {
            return;
        }
        record BranchProduct(long branchId, long productId) {}
        List<BranchProduct> rows = jdbc.sql("""
                SELECT DISTINCT r.branch_id, l.product_id FROM receipt_line l JOIN receipt r ON r.id = l.receipt_id WHERE r.id = :r""")
                .param("r", receiptId)
                .query((rs, n) -> new BranchProduct(rs.getLong("branch_id"), rs.getLong("product_id"))).list();
        if (!rows.isEmpty()) {
            lockUncoded(rows.getFirst().branchId(), rows.stream().map(BranchProduct::productId).toList());
        }
    }

    /**
     * MK2 «kodsiz qoldiq» uchun umumiy SQL ({@link #uncodedLeft} va «Kodlar qoldigʻi» hisoboti bir xil hisoblaydi): hali sotilmagan
     * buyurtmalardagi faol dona kodlari (reyestrdagisi ham, yoʻgʻi ham) — filial × mahsulot boʻyicha.
     */
    public static final String ACTIVE_ORDER_UNITS = """
            SELECT o.branch_id, l.product_id, sum(m.units) AS n FROM sales_order_mark m JOIN sales_order_line l ON l.id = m.line_id
            JOIN sales_order o ON o.id = l.order_id
            WHERE m.status = 'ACTIVE' AND m.kind <> 'A'
              AND NOT EXISTS (SELECT 1 FROM sale s WHERE s.order_id = o.id AND s.status = 'POSTED')
              AND NOT EXISTS (SELECT 1 FROM sales_return_pending rp WHERE rp.order_id = o.id AND rp.received_at IS NULL)
            GROUP BY o.branch_id, l.product_id""";

    /** Kodsiz qoldiq formulasi (umumiy): qoldiq − «Omborda»/«Zaxirada» kodlar − faol buyurtma donalari. Manfiy boʻlishi mumkin. */
    public static long uncoded(long stock, long inStock, long reserved, long activeOrderUnits) {
        return stock - inStock - reserved - activeOrderUnits;
    }

    /**
     * MK2: filialdagi mahsulotning «kodsiz qoldigʻi» (MK1 dan oldingi yoki kodi kiritilmagan kirim): tizimdagi qoldiq − reyestrda
     * «Omborda»/«Zaxirada» kodlar − hali sotilmagan buyurtmalardagi faol dona kodlari (reyestrdagisi ham, yoʻgʻi ham; joriy skaner
     * ham kiradi). Tovar sotuv oʻtkazilguncha qoldiqda turadi, shuning uchun markirovkadagi donalar ayriladi. Quti (SSCC) kodlari
     * hisobga olinmaydi (ichidagi donalar MK3 gacha reyestrda «Omborda» qoladi — ikki marta ayirilmasin). Manfiy — kodsiz dona
     * qolmagan.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public long uncodedLeft(long branchId, long productId) {
        return jdbc.sql("""
                SELECT (SELECT coalesce(sum(qty), 0) FROM stock_balance WHERE branch_id = :b AND product_id = :p) AS stock,
                       (SELECT count(*) FROM marking_code WHERE branch_id = :b AND product_id = :p AND status = 'IN_STOCK') AS in_stock,
                       (SELECT count(*) FROM marking_code WHERE branch_id = :b AND product_id = :p AND status = 'RESERVED') AS reserved,
                       (SELECT coalesce(sum(a.n), 0) FROM (""" + ACTIVE_ORDER_UNITS + """
                        ) a WHERE a.branch_id = :b AND a.product_id = :p) AS units""")
                .param("b", branchId).param("p", productId)
                .query((rs, n) -> uncoded(rs.getLong("stock"), rs.getLong("in_stock"), rs.getLong("reserved"), rs.getLong("units")))
                .single();
    }

    /**
     * MK2: qatʼiy rejim yoqilganda markirovkani yakunlashdan oldin buyurtmaning faol kodlari qayta tekshiriladi (rejim oʻchiq paytda
     * qabul qilinganlari ham): quti (SSCC) kodi; reyestrdagi, lekin shu buyurtmaga «Mijozga chiqdi» boʻlmagan kod; reyestrda yoʻq
     * kod — mahsulot kod bilan kuzatilsa va «kodsiz qoldiq» yetmasa. Qaytadi — shunday kodlar soni (0 — davom etish mumkin).
     * Chaqiruvchi avval {@link #lockUncoded} oladi.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public long strictViolations(long branchId, long orderId) {
        long bad = jdbc.sql("""
                SELECT count(*) FROM sales_order_mark m
                WHERE m.order_id = :o AND m.status = 'ACTIVE'
                  AND (m.kind = 'A' OR EXISTS (SELECT 1 FROM marking_code c WHERE c.gtin = m.gtin AND c.serial = m.serial
                        AND c.status <> 'VOID' AND NOT (c.status = 'SHIPPED_CUSTOMER' AND c.order_id = :o)))""")
                .param("o", orderId).query(Long.class).single();
        record Unregistered(long productId, long marks) {}
        List<Unregistered> rows = jdbc.sql("""
                SELECT l.product_id, count(*) AS n FROM sales_order_mark m JOIN sales_order_line l ON l.id = m.line_id
                WHERE m.order_id = :o AND m.status = 'ACTIVE' AND m.kind <> 'A'
                  AND NOT EXISTS (SELECT 1 FROM marking_code c WHERE c.gtin = m.gtin AND c.serial = m.serial AND c.status <> 'VOID')
                  AND EXISTS (SELECT 1 FROM marking_code c WHERE c.branch_id = :b AND c.product_id = l.product_id AND c.status <> 'VOID')
                GROUP BY l.product_id ORDER BY l.product_id""")
                .param("o", orderId).param("b", branchId)
                .query((rs, n) -> new Unregistered(rs.getLong("product_id"), rs.getLong("n"))).list();
        for (Unregistered u : rows) {
            long left = uncodedLeft(branchId, u.productId());
            if (left < 0) {
                bad += Math.min(u.marks(), -left);
            }
        }
        return bad;
    }

    private record Row(long id, String status, Long orderId, long branchId) {}

    /** Faol (bekor qilinmagan) kod — qulflab. */
    private Optional<Row> lock(String gtin, String serial) {
        return jdbc.sql("""
                SELECT id, status, order_id, branch_id FROM marking_code WHERE gtin = :g AND serial = :s AND status <> 'VOID' FOR UPDATE""")
                .param("g", gtin).param("s", serial)
                .query((rs, n) -> new Row(rs.getLong("id"), rs.getString("status"), rs.getObject("order_id", Long.class),
                        rs.getLong("branch_id")))
                .optional();
    }

    /**
     * Buyurtma markirovkasida dona kodi qabul qilindi (chaqiruvchi tranzaksiyasida). Kod reyestrda boʻlsa — «Mijozga chiqdi»
     * (buyurtma bogʻlanadi); boʻlmasa — faqat natija qaytadi, hech narsa toʻxtamaydi. Kalit oʻchiq — reyestrga umuman tegilmaydi.
     * Kod boshqa filialniki yoki «Omborda»/«Zaxirada» emas — koʻchirilmaydi ({@link ScanOutcome#MISMATCH}).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public ScanOutcome shippedToCustomer(long branchId, long productId, String gtin, String serial, long orderId, String orderNumber,
            long employeeId) {
        if (!features.isOn(Feature.NEW_FEATURES)) {
            return ScanOutcome.UNTRACKED;
        }
        Optional<Row> row = lock(gtin, serial);
        if (row.isEmpty()) {
            boolean tracked = jdbc.sql("""
                    SELECT EXISTS (SELECT 1 FROM marking_code WHERE branch_id = :b AND product_id = :p AND status <> 'VOID')""")
                    .param("b", branchId).param("p", productId).query(Boolean.class).single();
            return tracked ? ScanOutcome.NOT_IN_REGISTRY : ScanOutcome.UNTRACKED;
        }
        Row r = row.get();
        if (Status.SHIPPED_CUSTOMER.name().equals(r.status()) && Long.valueOf(orderId).equals(r.orderId())) {
            return ScanOutcome.SHIPPED;
        }
        boolean available = Status.IN_STOCK.name().equals(r.status()) || Status.RESERVED.name().equals(r.status());
        if (r.branchId() != branchId || !available) {
            return ScanOutcome.MISMATCH;
        }
        move(r, Status.SHIPPED_CUSTOMER, orderId, DOC_ORDER, orderId, orderNumber, employeeId);
        return ScanOutcome.SHIPPED;
    }

    /**
     * Markirovkada qabul qilingan kod olib tashlandi yoki boʻshatildi (buyurtma bekor qilindi, yigʻishga qaytarildi): shu
     * buyurtmaga chiqqan kod omborga qaytadi. Kod boshqa buyurtmaga bogʻlangan yoki reyestrda yoʻq boʻlsa — hech narsa.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void unshipped(String gtin, String serial, long orderId, String orderNumber, long employeeId) {
        lock(gtin, serial)
                .filter(r -> Status.SHIPPED_CUSTOMER.name().equals(r.status()) && Long.valueOf(orderId).equals(r.orderId()))
                .ifPresent(r -> move(r, Status.IN_STOCK, null, DOC_ORDER, orderId, orderNumber, employeeId));
    }

    /**
     * Buyurtmaning bir nechta kodi boʻshatildi (bekor qilish, yigʻishga qaytarish): avval shu buyurtmaga chiqqan barcha kodlar
     * {@code marking_code.id} tartibida qulflanadi ({@link #voidReceipt} bilan bir xil tartib — deadlock yoʻq), soʻng har biri
     * omborga qaytadi. {@code units} — [GTIN, seriya] juftlari.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void unshippedAll(List<List<String>> units, long orderId, String orderNumber, long employeeId) {
        if (units.isEmpty()) {
            return;
        }
        jdbc.sql("SELECT id FROM marking_code WHERE order_id = :o AND status = 'SHIPPED_CUSTOMER' ORDER BY id FOR UPDATE")
                .param("o", orderId).query(Long.class).list();
        for (List<String> u : units) {
            unshipped(u.get(0), u.get(1), orderId, orderNumber, employeeId);
        }
    }

    /**
     * Bir soʻrovda bir nechta kod ketma-ket qayta ishlanadi (masalan, markirovkada fayldan yuklash): avval reyestrdagi shu faol
     * kodlar {@code marking_code.id} tartibida qulflanadi ({@link #voidReceipt}, {@link #unshippedAll} bilan bir xil tartib), soʻng
     * har biri fayl tartibida koʻchiriladi — parallel soʻrovlar bir-birini kutib qolmaydi. {@code units} — [GTIN, seriya] juftlari.
     * Kalit oʻchiq — hech narsa.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockAll(List<List<String>> units) {
        if (units.isEmpty() || !features.isOn(Feature.NEW_FEATURES)) {
            return;
        }
        List<String> keys = units.stream()
                .filter(u -> u.get(0) != null && u.get(0).length() == 14 && u.get(1) != null && u.get(1).indexOf('\n') < 0)
                .map(u -> u.get(0) + u.get(1)).distinct().toList();
        if (keys.isEmpty()) {
            return;
        }
        jdbc.sql("""
                SELECT m.id FROM marking_code m
                JOIN (SELECT CAST(left(k, 14) AS char(14)) AS g, substr(k, 15) AS s FROM unnest(string_to_array(:keys, E'\\n')) AS k) x
                  ON m.gtin = x.g AND m.serial = x.s
                WHERE m.status <> 'VOID' ORDER BY m.id FOR UPDATE OF m""")
                .param("keys", String.join("\n", keys)).query(Long.class).list();
    }

    /**
     * Kirim bekor qilindi (chaqiruvchi tranzaksiyasida): omborda yoki zaxirada turgan kodlari «Bekor qilingan» — yozuv tarixda
     * qoladi, kod boshqa kirimga qayta kiritiladi. Chiqib ketgan (mijozga / zaxira kodlarga) yoki qaytgan kod oʻzgarmaydi — uning
     * tarixi saqlanadi (kirimni bekor qilish qoidalari oʻzgarmaydi). Qaytadi — bekor qilingan kodlar soni.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public int voidReceipt(long receiptId, String receiptNumber, long employeeId, String reason) {
        jdbc.sql("SELECT id FROM marking_code WHERE receipt_id = :r AND status IN ('IN_STOCK', 'RESERVED') ORDER BY id FOR UPDATE")
                .param("r", receiptId).query(Long.class).list();
        jdbc.sql("""
                INSERT INTO marking_code_event (code_id, from_status, to_status, doc_type, doc_id, doc_number, reason, employee_id)
                SELECT id, status, 'VOID', :dt, :d, :dn, :why, :e FROM marking_code WHERE receipt_id = :d AND status IN ('IN_STOCK', 'RESERVED')""")
                .param("dt", DOC_RECEIPT).param("d", receiptId).param("dn", receiptNumber).param("why", truncate(reason))
                .param("e", employeeId).update();
        return jdbc.sql("""
                UPDATE marking_code SET status = 'VOID', order_id = NULL, updated_at = now(), version = version + 1
                WHERE receipt_id = :r AND status IN ('IN_STOCK', 'RESERVED')""")
                .param("r", receiptId).update();
    }

    private static String truncate(String s) {
        return s == null || s.length() <= 500 ? s : s.substring(0, 500);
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
