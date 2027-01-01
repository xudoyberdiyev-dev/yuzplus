package uz.yuzplus.shared.db;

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
 * <p>Kalit boshqa xodimniki boʻlsa — 409 ({@code request.keyReused}): begona hujjat kalit bilan ochilmaydi.
 */
@Component
public class ClientRequests {

    /** Kalitli hujjat jadvallari (V209). Nom SQL ga matn sifatida qoʻyiladi — faqat shu roʻyxatdan. */
    public enum Doc {
        CUSTOMER_PAYMENT("customer_payment"),
        SUPPLIER_PAYMENT("supplier_payment"),
        CASH_OP("cash_op"),
        MONEY_TRANSFER("money_transfer"),
        CUSTOMER_RETURN("customer_return");

        private final String table;

        Doc(String table) {
            this.table = table;
        }
    }

    private final JdbcClient jdbc;

    public ClientRequests(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Kalitni qulflaydi (tranzaksiya oxirigacha) va shu kalit bilan avval yaratilgan hujjat id sini qaytaradi. Kalit {@code null} —
     * himoyasiz (eski mijozlar), boʻsh.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Long> replay(Doc doc, UUID key, long employeeId) {
        if (key == null) {
            return Optional.empty();
        }
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtext('client-request:' || :k)::bigint # yuzplus_lock_salt())")
                .param("k", key.toString())
                .query((rs, i) -> 1)
                .list();
        record Found(long id, long createdBy) {}
        Optional<Found> found = jdbc.sql("SELECT id, created_by FROM " + doc.table + " WHERE client_request_id = :k")
                .param("k", key)
                .query((rs, i) -> new Found(rs.getLong("id"), rs.getLong("created_by")))
                .optional();
        if (found.isPresent() && found.get().createdBy() != employeeId) {
            throw YuzplusException.conflict("request.keyReused");
        }
        return found.map(Found::id);
    }
}
