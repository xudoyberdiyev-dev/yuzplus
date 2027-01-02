package uz.yuzplus.identity.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.UniqueCodes;
import uz.yuzplus.shared.error.YuzplusException;

/**
 * {@link AuthService#reload} tashqi tranzaksiya ichida kutilgan rad (bloklangan / topilmadi) bilan yiqilsa, tashqi tranzaksiya
 * «rollback-only» boʻlib qolmaydi: chaqiruvchi ({@code noRollbackFor} bilan, masalan mobil kirish) oʻz yozuvlarini saqlaydi va
 * 403 oʻrniga {@code UnexpectedRollbackException} (500) chiqmaydi.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class AuthReloadTransactionIT {

    @Autowired
    AuthService auth;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PlatformTransactionManager transactions;

    @Test
    void expectedRejectionKeepsOuterTransactionCommittable() {
        long blocked = employee("BLOCKED");
        long active = employee("ACTIVE");
        String marker = "Qayta oʻqish " + UniqueCodes.hex(6);

        assertThatCode(() -> new TransactionTemplate(transactions).executeWithoutResult(st -> {
            jdbc.sql("UPDATE employee SET full_name = :n WHERE id = :id").param("n", marker).param("id", active).update();
            assertThatThrownBy(() -> auth.reload(blocked)).isInstanceOf(YuzplusException.class).hasMessage("auth.blocked");
            assertThatThrownBy(() -> auth.reload(-1L)).isInstanceOf(YuzplusException.class).hasMessage("auth.unauthorized");
            assertThat(st.isRollbackOnly()).isFalse();
            // oddiy qayta oʻqish ham shu tranzaksiyada ishlaydi
            assertThat(((YuzplusPrincipal) auth.reload(active).getPrincipal()).fullName()).isEqualTo(marker);
        })).doesNotThrowAnyException();

        assertThat(jdbc.sql("SELECT full_name FROM employee WHERE id = :id").param("id", active).query(String.class).single())
                .isEqualTo(marker);
    }

    private long employee(String status) {
        return jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password, status, blocked_reason)
                SELECT :l, 'Sinov', id, 'x', false, :s, CASE WHEN :s = 'BLOCKED' THEN 'sinov' END FROM role WHERE code = 'OPERATOR'
                RETURNING id""")
                .param("l", "rl" + UniqueCodes.hex(8))
                .param("s", status)
                .query(Long.class)
                .single();
    }
}
