package uz.yuzplus.catalog;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Instant;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * HT-3 (egasi 16.12.2026): mijozning xaritadagi nuqtasi — boshqa modullar uchun ochiq (haydovchi GPS, keyin agent ilovasi).
 * Nuqta faqat BOʻSH boʻlsa yoziladi: qoʻlda yoki avval kiritilgan nuqta ustidan yozilmaydi. Karta versiyasi oshirilmaydi
 * (operator kartani tahrirlayotgan boʻlsa — toʻqnashuv boʻlmasin). Ruxsat — chaqiruvchida.
 */
@Service
public class CustomerLocations {

    /** Nuqta manbai (V165 `counterparty.geo_source`). */
    public enum Source { DRIVER, AGENT, MANUAL }

    private final JdbcClient jdbc;

    CustomerLocations(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Mijoz nuqtasi boʻsh boʻlsa — toʻldiradi; {@code true} — yozildi. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean fillIfEmpty(long customerId, BigDecimal lat, BigDecimal lng, Source source, Instant at) {
        return jdbc.sql("""
                UPDATE counterparty SET geo_lat = :lat, geo_lng = :lng, geo_source = :src, geo_at = :at
                WHERE id = :id AND is_customer AND geo_lat IS NULL""")
                .param("lat", lat.setScale(6, RoundingMode.HALF_UP))
                .param("lng", lng.setScale(6, RoundingMode.HALF_UP))
                .param("src", source.name())
                .param("at", Timestamp.from(at))
                .param("id", customerId)
                .update() == 1;
    }
}
