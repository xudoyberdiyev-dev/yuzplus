package uz.yuzplus.shared.security;

import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import uz.yuzplus.shared.error.YuzplusException;

/**
 * OK2 (egasi 01.12.2026): operator cheklovi — {@code clients.zoneOnly} ruxsati bor xodim faqat oʻziga (bugungi sanada)
 * biriktirilgan savdo zonalaridagi mijozlarni koʻradi va faqat ulardan buyurtma oladi. Zonasiz mijoz — koʻrinmaydi.
 * Boshqa rollarga taʼsir yoʻq (ruxsat standartda faqat Operatorda; Rollar matritsasida sozlanadi).
 */
@Component
public class ClientZoneScope {

    public static final String AUTHORITY = "clients.zoneOnly";

    /** SQL parametri nomi: {@link #predicate(String)} bilan birga {@code :zoneOp} ga {@link #restrictedOperator()} qiymati beriladi. */
    public static final String PARAM = "zoneOp";

    private static final String SUPPLIERS_VIEW = "suppliers.view";

    private final JdbcClient jdbc;
    private final CurrentActor currentActor;

    public ClientZoneScope(JdbcClient jdbc, CurrentActor currentActor) {
        this.jdbc = jdbc;
        this.currentActor = currentActor;
    }

    /** Cheklangan boʻlsa — joriy xodim id si (zona egasi sifatida tekshiriladi), aks holda boʻsh. */
    public Optional<Long> restrictedOperator() {
        if (!Authorities.has(AUTHORITY)) {
            return Optional.empty();
        }
        return currentActor.current().map(Actor::employeeId);
    }

    /**
     * Mijoz koʻrinadimi: {@code idExpr} (masalan {@code c.id}) mijozining biror filial shartida zona bor va u zona bugun shu
     * operatorga tegishli. Parametr: {@code :zoneOp}.
     */
    public static String predicate(String idExpr) {
        return "EXISTS (SELECT 1 FROM counterparty_branch_terms zt WHERE zt.counterparty_id = " + idExpr
                + " AND zt.sales_zone_id IS NOT NULL"
                + " AND sales_zone_operator_on(zt.sales_zone_id, (now() AT TIME ZONE 'Asia/Tashkent')::date) = :" + PARAM + ")";
    }

    /**
     * V1T-2(a): buyurtma koʻrinadimi — mijozi operator zonasida YOKI buyurtmani operatorning oʻzi yaratgan.
     * Parametr: {@code :zoneOp}.
     */
    public static String orderPredicate(String customerExpr, String creatorExpr) {
        return "(" + predicate(customerExpr) + " OR " + creatorExpr + " = :" + PARAM + ")";
    }

    /** V1T-2(a): buyurtma (mijozi, yaratuvchisi) joriy xodimga koʻrinadimi. */
    public boolean orderVisible(long customerId, long createdBy) {
        Optional<Long> op = restrictedOperator();
        return op.isEmpty() || op.get() == createdBy || visible(customerId);
    }

    /**
     * Mijoz kontekstida (qarz, toʻlov, buyurtma, akt sverka …) — qatʼiy: zonasi operatorniki boʻlmasa koʻrinmaydi (sof taʼminotchi ham).
     * Umumiy kontragent kartasi uchun — {@link #counterpartyVisible(long)}.
     */
    public boolean visible(long counterpartyId) {
        Optional<Long> op = restrictedOperator();
        if (op.isEmpty()) {
            return true;
        }
        return jdbc.sql("SELECT " + predicate(":cp"))
                .param("cp", counterpartyId)
                .param(PARAM, op.get())
                .query(Boolean.class)
                .single();
    }

    /**
     * Kontragent kartasi (mijoz yoki taʼminotchi) koʻrinadimi — roʻyxat, sharh va global qidiruvdagi qoida
     * {@code NOT c.is_customer OR zona}: sof taʼminotchi (mijoz emas) zonaga bogʻliq emas, lekin faqat {@code suppliers.view} egasiga;
     * mijoz (taʼminotchi ham boʻlsa) — operator zonasida boʻlsa. Cheklanmagan xodimga — har doim.
     */
    public boolean counterpartyVisible(long counterpartyId) {
        Optional<Long> op = restrictedOperator();
        if (op.isEmpty()) {
            return true;
        }
        boolean suppliers = Authorities.has(SUPPLIERS_VIEW);
        return jdbc.sql("SELECT CASE WHEN NOT c.is_customer THEN :sup ELSE " + predicate("c.id") + " END FROM counterparty c WHERE c.id = :cp")
                .param("cp", counterpartyId)
                .param("sup", suppliers)
                .param(PARAM, op.get())
                .query(Boolean.class)
                .optional()
                .orElse(false);
    }

    /** {@link #counterpartyVisible(long)} boʻlmasa — 404. */
    public void requireCounterpartyVisible(long counterpartyId) {
        if (!counterpartyVisible(counterpartyId)) {
            throw YuzplusException.notFound("error.notFound");
        }
    }

    /** Koʻrinmasa — 404 (mavjudligi oshkor qilinmaydi). */
    public void requireVisible(long counterpartyId) {
        if (!visible(counterpartyId)) {
            throw YuzplusException.notFound("error.notFound");
        }
    }
}
