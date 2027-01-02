package uz.yuzplus.shared.tenant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Ishga tushishda: bir nechta faol kompaniya bor, lekin qatʼiy rejim ({@code yuzplus.tenant.strict}) yoki kompaniya baza
 * rollari ({@code yuzplus.tenant.db-roles}) oʻchiq — aniq ERROR log. Ilova toʻxtatilmaydi (ishlayotgan production buzilmasin);
 * platforma panelida ham ogohlantirish chiqadi ({@link TenantRoles#secondLayer()}), yangi kompaniya yaratish esa rad etiladi.
 */
@Component
class TenantIsolationCheck {

    private static final Logger log = LoggerFactory.getLogger(TenantIsolationCheck.class);

    private final Tenants tenants;
    private final TenantRoles roles;

    TenantIsolationCheck(Tenants tenants, TenantRoles roles) {
        this.tenants = tenants;
        this.roles = roles;
    }

    @EventListener(ApplicationReadyEvent.class)
    void check() {
        int active;
        try {
            active = tenants.active().size();
        } catch (RuntimeException e) {
            log.error("Kompaniyalar ajratilishi tekshirilmadi: kompaniyalar roʻyxati oʻqilmadi", e); // ilova toʻxtatilmaydi
            return;
        }
        if (!problem(active, TenantContext.strict(), roles.enabled())) {
            return;
        }
        log.error("Kompaniyalar ajratilishi toʻliq yoqilmagan: faol kompaniyalar {} ta, qatʼiy rejim {}, baza rollari {}. "
                        + "YUZPLUS_TENANT_STRICT=true va YUZPLUS_TENANT_DB_ROLES=true ni yoqing (docs/RAILWAY.md).",
                active, TenantContext.strict(), roles.enabled());
    }

    static boolean problem(int activeCompanies, boolean strict, boolean dbRoles) {
        return activeCompanies > 1 && !(strict && dbRoles);
    }
}
