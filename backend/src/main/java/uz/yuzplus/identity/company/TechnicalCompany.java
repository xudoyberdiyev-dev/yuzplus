package uz.yuzplus.identity.company;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * TOP-TOZA START (P28): texnik 1-kompaniya — toza oʻrnatishdagi boʻsh {@code public}. Super admin panelida u yoʻq: roʻyxat,
 * karta, hisoblagichlar va statistikaga kirmaydi, u boʻyicha amal «topilmadi» bilan rad etiladi.
 */
@Component
class TechnicalCompany {

    /** {@code platform.company c} uchun filtr: faqat haqiqiy (texnik boʻlmagan) kompaniyalar. */
    static final String VISIBLE = "NOT c.technical";

    private final JdbcClient jdbc;

    TechnicalCompany(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    boolean is(long companyId) {
        return TenantContext.callPlatform(() -> jdbc.sql("SELECT EXISTS (SELECT 1 FROM platform.company WHERE id = :c AND technical)")
                .param("c", companyId).query(Boolean.class).single());
    }

    /** Texnik kompaniya — 404 (panelda mavjud emas). */
    void requireVisible(long companyId) {
        if (is(companyId)) {
            throw YuzplusException.notFound("error.notFound");
        }
    }
}
