package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import uz.yuzplus.shared.tenant.Tenant;

/** Orqaga qaytarishdagi xato yutilmaydi: logga yoziladi va asl xatoga «suppressed» boʻlib qoʻshiladi (asl xato oʻzgarmaydi). */
class CompanyProvisionerRollbackTest {

    @Test
    void rollbackFailureIsAttachedToOriginalError() {
        JdbcClient jdbc = mock(JdbcClient.class);
        IllegalStateException dbDown = new IllegalStateException("baza ulanmadi");
        when(jdbc.sql(anyString())).thenThrow(dbDown);
        CompanyProvisioner p = new CompanyProvisioner(jdbc, null, null, null, null, true);
        RuntimeException original = new RuntimeException("flyway yiqildi");

        assertThatCode(() -> p.rollback(new Tenant(4242, "c_4242"), original)).doesNotThrowAnyException();

        assertThat(original.getMessage()).isEqualTo("flyway yiqildi");
        assertThat(original.getSuppressed()).containsExactly(dbDown);
    }
}
