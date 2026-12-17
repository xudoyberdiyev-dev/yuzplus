package uz.yuzplus.shared.tenant;

import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Faol kompaniyalar va ular boʻyicha aylanish (SA0-1).
 *
 * <p>SA0-1 da roʻyxat — faqat 1-kompaniya ({@code public}). SA0-2 da {@code platform.company} dan oʻqiladi.
 * Rejali ishlar shu yerdan oʻtadi: har kompaniya oʻz kontekstida, bittasidagi xato qolganlarini toʻxtatmaydi; oxirida
 * birinchi xato qayta tashlanadi (rejali vazifalar ijrochisi uni «Tizim holati» jurnaliga yozadi).
 */
@Component
public class Tenants {

    private static final Logger log = LoggerFactory.getLogger(Tenants.class);

    public List<Tenant> active() {
        return List.of(Tenant.DEFAULT);
    }

    public void forEachActive(String job, Runnable task) {
        RuntimeException first = null;
        for (Tenant t : active()) {
            try {
                TenantContext.runAs(t, task);
            } catch (RuntimeException e) {
                log.error("Rejali vazifa xatosi: {} (kompaniya {})", job, t.companyId(), e);
                if (first == null) {
                    first = e;
                } else {
                    first.addSuppressed(e);
                }
            }
        }
        if (first != null) {
            throw first;
        }
    }
}
