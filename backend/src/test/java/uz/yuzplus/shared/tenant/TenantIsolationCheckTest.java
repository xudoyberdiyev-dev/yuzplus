package uz.yuzplus.shared.tenant;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class TenantIsolationCheckTest {

    @Test
    void problemOnlyWithSeveralCompaniesAndIncompleteIsolation() {
        assertThat(TenantIsolationCheck.problem(1, false, false)).isFalse();
        assertThat(TenantIsolationCheck.problem(2, true, true)).isFalse();
        assertThat(TenantIsolationCheck.problem(2, false, true)).isTrue();
        assertThat(TenantIsolationCheck.problem(2, true, false)).isTrue();
        assertThat(TenantIsolationCheck.problem(3, false, false)).isTrue();
    }
}
