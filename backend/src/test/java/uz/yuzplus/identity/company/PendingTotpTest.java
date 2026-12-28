package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class PendingTotpTest {

    private static final Instant NOW = Instant.parse("2026-12-28T08:00:00Z");

    @Test
    void roundTripAndTenMinuteLifetime() {
        PendingTotp p = PendingTotp.parse(PendingTotp.start(7, "SIR234", "xesh-1", NOW).encode()).orElseThrow();
        assertThat(p.accountId()).isEqualTo(7);
        assertThat(p.secret()).isEqualTo("SIR234");
        assertThat(p.expired(NOW.plusSeconds(599))).isFalse();
        assertThat(p.expired(NOW.plusSeconds(600))).isTrue();
        assertThat(p.samePassword("xesh-1")).isTrue();
        assertThat(p.samePassword("xesh-2")).isFalse();
    }

    @Test
    void malformedOrOldFormatIsRejected() {
        assertThat(PendingTotp.parse(null)).isEmpty();
        assertThat(PendingTotp.parse(5L)).isEmpty();
        assertThat(PendingTotp.parse("7:SIR234")).isEmpty();
        assertThat(PendingTotp.parse("a:b:c:d")).isEmpty();
    }
}
