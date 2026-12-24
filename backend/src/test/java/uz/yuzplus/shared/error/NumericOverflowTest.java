package uz.yuzplus.shared.error;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

class NumericOverflowTest {

    @Test
    void detectsPostgresNumericOverflowAnywhereInCauseChain() {
        // PostgreSQL SQLSTATE 22003 — «numeric field overflow»: umumiy ushlagich uni 500 emas, 400 qiladi.
        SQLException overflow = new SQLException("numeric field overflow", "22003");
        assertThat(GlobalExceptionHandler.numericOverflow(new DataIntegrityViolationException("x", overflow))).isTrue();
        assertThat(GlobalExceptionHandler.numericOverflow(new RuntimeException(new DataIntegrityViolationException("x", overflow)))).isTrue();
        assertThat(GlobalExceptionHandler.numericOverflow(new DataIntegrityViolationException("x", new SQLException("unique", "23505")))).isFalse();
        assertThat(GlobalExceptionHandler.numericOverflow(new IllegalStateException("boshqa"))).isFalse();
    }
}
