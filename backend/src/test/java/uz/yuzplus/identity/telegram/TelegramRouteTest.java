package uz.yuzplus.identity.telegram;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;
import org.junit.jupiter.api.Test;
import uz.yuzplus.shared.tenant.Tenant;

/** SA0-3 (7a-15): Telegram ulash kodi va tugma maʼlumoti → kompaniya; prefikssiz — 1-kompaniya (eski xabarlar). */
class TelegramRouteTest {

    private static final Tenant B = new Tenant(2, "c_0002");

    private static Optional<Tenant> lookup(long id) {
        return id == 2 ? Optional.of(B) : Optional.empty();
    }

    @Test
    void routes() {
        assertThat(TelegramApprovals.route("oa:15", '.', TelegramRouteTest::lookup)).isEqualTo(new TelegramApprovals.Routed(Optional.of(Tenant.DEFAULT), "oa:15"));
        assertThat(TelegramApprovals.route("c2.oa:15", '.', TelegramRouteTest::lookup)).isEqualTo(new TelegramApprovals.Routed(Optional.of(B), "oa:15"));
        assertThat(TelegramApprovals.route("c2-abc", '-', TelegramRouteTest::lookup)).isEqualTo(new TelegramApprovals.Routed(Optional.of(B), "abc"));
        assertThat(TelegramApprovals.route("c1.td:3", '.', TelegramRouteTest::lookup).tenant()).contains(Tenant.DEFAULT);
        // toʻxtatilgan / yoʻq kompaniya — hech qayerga
        assertThat(TelegramApprovals.route("c7.oa:1", '.', TelegramRouteTest::lookup).tenant()).isEmpty();
        // eski kod (hex) — 1-kompaniya
        assertThat(TelegramApprovals.route("0a1b2c", '-', TelegramRouteTest::lookup).tenant()).contains(Tenant.DEFAULT);
    }
}
