package uz.yuzplus.shared.db;

import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.shared.error.YuzplusException;

/**
 * Takroriy yuborishdan himoya (20-ssenariy «uzilgan soʻrov»): soʻrov serverda bajarildi, javob esa brauzerga yetmadi — xodim qayta
 * bosadi. Frontend forma ochilganda bitta kalit ({@code clientRequestId}, UUID) yaratadi va har urinishda shuni yuboradi. Yaratish
 * metodi tranzaksiya boshida {@link #replay} ni chaqiradi: shu kalit bilan hujjat bor boʻlsa — uning id si (chaqiruvchi yangisini
 * yaratmay, mavjudini qaytaradi), yoʻq boʻlsa — boʻsh, va yangi qator {@code client_request_id} bilan yoziladi.
 *
 * <p>Poyga: kalit boʻyicha tranzaksiya oxirigacha qulf ({@code pg_advisory_xact_lock}) — bir kalitli ikki parallel soʻrovdan ikkinchisi
 * birinchisi tugashini kutadi va uning hujjatini topadi (UNIQUE indeks — qoʻshimcha himoya). Tekshiruv (qoldiq, limit …) qulf va
 * qidiruvdan KEYIN: takror soʻrov birinchisi oʻzgartirgan holat boʻyicha rad etilmaydi, oʻsha hujjat qaytadi.
 *
 * <p>Kalit boshqa xodimniki boʻlsa — 409 ({@code request.keyReused}): begona hujjat kalit bilan ochilmaydi. Kalit oʻsha, lekin asosiy
 * maydonlar (summa, hisob, kontragent, sana …) saqlangan hujjatdan farq qilsa — 409 ({@code request.changed}, hujjat raqami va
 * {@code ref} bilan): ekrandagidan boshqa summa hech qachon jimgina qaytmaydi / oʻtmaydi.
 */
@Component
public class ClientRequests {

    /** Kalitli hujjat jadvallari (V209, V211–V213). Nom va ifodalar SQL ga matn sifatida qoʻyiladi — faqat shu roʻyxatdan. */
    public enum Doc {
        CUSTOMER_PAYMENT("customer_payment"),
        SUPPLIER_PAYMENT("supplier_payment"),
        CASH_OP("cash_op"),
        MONEY_TRANSFER("money_transfer"),
        CUSTOMER_RETURN("customer_return"),
        ADVANCE_OFFSET("advance_offset"),
        BRANCH_PAYMENT("branch_payment"),
        /** Xodim kamomadi jurnali — oʻz raqami yoʻq: KO raqami (qaytardi) yoki summa (hisobdan chiqarish). */
        EMPLOYEE_SHORTAGE("employee_shortage", "client_request_id", """
                coalesce((SELECT c.number FROM cash_op c WHERE c.id = cash_op_id),
                         replace(replace(to_char(amount, 'FM9,999,999,999,999,990.00'), ',', chr(160)), '.', ','))"""),
        WRITE_OFF("write_off"),
        ZONE_TRANSFER("zone_transfer"),
        WAREHOUSE_TRANSFER("warehouse_transfer"),
        BRANCH_SALE("branch_sale"),
        SUPPLIER_RETURN("supplier_return"),
        RECEIPT("receipt"),
        EXPECTED_RECEIPT("expected_receipt"),
        /** Oʻz raqami yoʻq — xabarda KO raqami. */
        TRIP_ADVANCE("trip_advance", "client_request_id", "(SELECT c.number FROM cash_op c WHERE c.id = trip_advance.cash_op_id)"),
        /** Kaliti — V114 dagi {@code client_uuid} (mobil ilova); raqami yoʻq — xabarda summa. */
        TRIP_EXPENSE("trip_expense", "client_uuid", "translate(to_char(amount, 'FM999,999,999,999,999,990.00'), ',.', '\u00A0,')");

        private final String table;
        private final String keyColumn;
        private final String label;

        Doc(String table) {
            this(table, "client_request_id", "number");
        }

        Doc(String table, String keyColumn, String label) {
            this.table = table;
            this.keyColumn = keyColumn;
            this.label = label;
        }
    }

    private static final Object NONE = new Object();

    private final JdbcClient jdbc;

    public ClientRequests(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Kalitni qulflaydi (tranzaksiya oxirigacha) va shu kalit bilan avval yaratilgan hujjat id sini qaytaradi. Kalit {@code null} —
     * himoyasiz (eski mijozlar), boʻsh. {@code expected} — ustun → soʻrovdagi qiymat ({@code null} qiymat solishtirilmaydi): birortasi
     * saqlangandan farq qilsa — {@link #changed}.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Long> replay(Doc doc, UUID key, long employeeId, Map<String, ?> expected) {
        if (key == null) {
            return Optional.empty();
        }
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('client-request:' || :k, 0) # yuzplus_lock_salt())")
                .param("k", key.toString())
                .query((rs, i) -> 1)
                .list();
        // Ustun nomlari — chaqiruvchi koddagi oʻzgarmaslar (soʻrovdan emas)
        String cols = expected.keySet().stream().map(c -> ", " + c).reduce("", String::concat);
        Optional<Map<String, Object>> found = jdbc.sql("SELECT id, created_by" + cols + " FROM " + doc.table + " WHERE " + doc.keyColumn + " = :k")
                .param("k", key)
                .query((rs, i) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", rs.getLong("id"));
                    row.put("created_by", rs.getLong("created_by"));
                    for (String c : expected.keySet()) {
                        row.put(c, rs.getObject(c));
                    }
                    return row;
                })
                .optional();
        if (found.isEmpty()) {
            return Optional.empty();
        }
        Map<String, Object> row = found.get();
        long id = (Long) row.get("id");
        if ((Long) row.get("created_by") != employeeId) {
            throw YuzplusException.conflict("request.keyReused");
        }
        for (Map.Entry<String, ?> e : expected.entrySet()) {
            if (!same(row.get(e.getKey()), e.getValue())) {
                throw changed(doc, id);
            }
        }
        return Optional.of(id);
    }

    /** Kalit oʻsha, mazmun boshqa: 409 {@code request.changed} (hujjat raqami bilan; {@code ref} — frontend hujjatni ochadi). */
    public YuzplusException changed(Doc doc, long id) {
        String number = jdbc.sql("SELECT " + doc.label + " FROM " + doc.table + " WHERE id = :id").param("id", id).query(String.class).single();
        return YuzplusException.conflict("request.changed", number).withRef(doc.table, id);
    }

    /** Ustun → qiymat juftlari ({@code null} qiymat mumkin — solishtirilmaydi). */
    public static Map<String, Object> fields(Object... columnValue) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < columnValue.length; i += 2) {
            m.put((String) columnValue[i], columnValue[i + 1]);
        }
        return m;
    }

    /** Pul satri soʻrovdan: boʻsh yoki oʻqib boʻlmasa — 400 (solishtirilmasdan eski hujjat jimgina qaytmasin). */
    public static BigDecimal amount(String raw) {
        return uz.yuzplus.shared.money.Money.parseInput(raw)
                .map(uz.yuzplus.shared.money.Money::amount)
                .orElseThrow(() -> YuzplusException.badRequest("payment.amountInvalid"));
    }

    /** Ixtiyoriy maydon aynan solishtiriladi: soʻrovda boʻsh ({@code null}) — saqlangani ham boʻsh boʻlishi shart. */
    public static Object exact(Object value) {
        return value == null ? NONE : value;
    }

    static boolean same(Object stored, Object wanted) {
        if (wanted == null) {
            return true;
        }
        if (wanted == NONE) {
            return stored == null;
        }
        if (stored == null) {
            return false;
        }
        if (wanted instanceof BigDecimal w) {
            return new BigDecimal(stored.toString()).compareTo(w) == 0;
        }
        if (wanted instanceof Number w) {
            return stored instanceof Number n && n.longValue() == w.longValue();
        }
        if (wanted instanceof LocalDate w) {
            LocalDate d = stored instanceof Date sd ? sd.toLocalDate() : LocalDate.parse(stored.toString());
            return d.equals(w);
        }
        return stored.toString().equals(wanted.toString());
    }
}
