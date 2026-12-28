package uz.yuzplus.shared.tenant;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/** TOP-TOZA START: texnik 1-kompaniya sozlamasi — berilmasa qatʼiy rejimga ergashadi, aniq qiymat ustun. */
class TenantConfigTest {

    @Test
    void technicalCompanyOneFollowsStrictUnlessSet() {
        assertThat(TenantConfig.technicalCompanyOne(new MockEnvironment())).isFalse();
        assertThat(TenantConfig.technicalCompanyOne(new MockEnvironment().withProperty("yuzplus.tenant.strict", "false"))).isFalse();
        assertThat(TenantConfig.technicalCompanyOne(new MockEnvironment().withProperty("yuzplus.tenant.strict", "true"))).isTrue();
        assertThat(TenantConfig.technicalCompanyOne(new MockEnvironment().withProperty("yuzplus.tenant.strict", "true")
                .withProperty("yuzplus.tenant.technical-company-one", "false"))).isFalse();
        assertThat(TenantConfig.technicalCompanyOne(new MockEnvironment()
                .withProperty("yuzplus.tenant.technical-company-one", "true"))).isTrue();
    }

    @Test
    void registrationSqlCarriesOnlyBooleanLiteral() {
        assertThat(CompanyOneSync.registerCompanyOne(true)).contains("SELECT true AND NOT EXISTS");
        assertThat(CompanyOneSync.registerCompanyOne(false)).contains("SELECT false AND NOT EXISTS");
    }
}
