package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** SA1-1: rollar matritsasi — dizayn (design/superadmin «Xodimlar va rollar») bilan bir xil. */
class PlatformRoleTest {

    @Test
    void matrixMatchesDesign() {
        for (PlatformRole.Perm p : PlatformRole.Perm.values()) {
            assertThat(PlatformRole.OWNER.allows(p.key)).as(p.key).isTrue();
        }
        // Qoʻllab-quvvatlash: koʻradi va murojaatlar; kompaniya qoʻsha/toʻxtata olmaydi, moliya yoʻq
        assertThat(PlatformRole.SUPPORT.allows("companies.view")).isTrue();
        assertThat(PlatformRole.SUPPORT.allows("support.assign")).isTrue();
        assertThat(PlatformRole.SUPPORT.allows("companies.create")).isFalse();
        assertThat(PlatformRole.SUPPORT.allows("home.finance")).isFalse();
        // Sotuv: kompaniya qoʻshish, tarif, modul; toʻxtatish — yoʻq
        assertThat(PlatformRole.SALES.allows("companies.create")).isTrue();
        assertThat(PlatformRole.SALES.allows("companies.modules")).isTrue();
        assertThat(PlatformRole.SALES.allows("companies.suspend")).isFalse();
        assertThat(PlatformRole.SALES.allows("billing.manage")).isFalse();
        // Buxgalter: toʻxtatish va toʻlovlar; kompaniya qoʻshish — yoʻq
        assertThat(PlatformRole.ACCOUNTANT.allows("companies.suspend")).isTrue();
        assertThat(PlatformRole.ACCOUNTANT.allows("billing.manage")).isTrue();
        assertThat(PlatformRole.ACCOUNTANT.allows("companies.create")).isFalse();
        // Faqat Egasi: audit, xodimlar, sozlamalar, tarif tahriri
        for (String k : new String[] {"audit.view", "staff.manage", "settings.manage", "tariffs.edit"}) {
            for (PlatformRole r : new PlatformRole[] {PlatformRole.SUPPORT, PlatformRole.SALES, PlatformRole.ACCOUNTANT}) {
                assertThat(r.allows(k)).as(r + " " + k).isFalse();
            }
        }
        assertThat(PlatformRole.OWNER.allows("nomalum.ruxsat")).isFalse();
    }
}
