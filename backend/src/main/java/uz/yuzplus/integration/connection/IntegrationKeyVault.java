package uz.yuzplus.integration.connection;

import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * INT-0: master-kalit ({@code YUZPLUS_INTEGRATION_MASTER_KEY}, base64 32 bayt) — faqat env’dan. Berilmagan yoki notoʻgʻri
 * boʻlsa ilova baribir ishga tushadi, faqat kalit kiritish taqiqlanadi (aniq xato). Master-kalit hech qachon logga yozilmaydi.
 */
@Component
class IntegrationKeyVault {

    private static final Logger log = LoggerFactory.getLogger(IntegrationKeyVault.class);

    private final Optional<KeyCipher> cipher;

    IntegrationKeyVault(@Value("${yuzplus.integration.master-key:}") String masterKey) {
        Optional<KeyCipher> c = Optional.empty();
        if (masterKey != null && !masterKey.isBlank()) {
            try {
                c = Optional.of(KeyCipher.fromBase64(masterKey));
            } catch (IllegalArgumentException e) {
                log.error("YUZPLUS_INTEGRATION_MASTER_KEY notoʻgʻri ({}): integratsiya kalitlarini kiritish oʻchiq", e.getMessage());
            }
        } else {
            log.info("YUZPLUS_INTEGRATION_MASTER_KEY berilmagan: integratsiya kalitlarini kiritish oʻchiq");
        }
        this.cipher = c;
    }

    Optional<KeyCipher> cipher() {
        return cipher;
    }

    /** AAD: {@code kompaniya:filial:provayder} — shifrni boshqa kompaniya, filial yoki provayder qatoriga koʻchirib boʻlmaydi. */
    static String aad(long branchId, IntegrationModels.Provider provider) {
        return aad(TenantContext.effective().companyId(), branchId, provider);
    }

    static String aad(long companyId, long branchId, IntegrationModels.Provider provider) {
        return companyId + ":" + branchId + ":" + provider.name();
    }
}
