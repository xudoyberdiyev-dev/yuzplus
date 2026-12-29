package uz.yuzplus.shared.error;

import static org.assertj.core.api.Assertions.assertThat;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;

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

    @Test
    void sqlOverflowGetsGenericNumberMessageNotMoneyDigits() {
        // 22003 har qanday son ustunida (miqdor, foiz) chiqishi mumkin — «16 xona» matni faqat Money xatolarida.
        SystemErrors errors = mock(SystemErrors.class);
        StaticMessageSource messages = new StaticMessageSource();
        messages.setUseCodeAsDefaultMessage(true);
        GlobalExceptionHandler handler = new GlobalExceptionHandler(messages, errors);
        var pd = handler.unexpected(new DataIntegrityViolationException("x", new SQLException("numeric field overflow", "22003")),
                new MockHttpServletRequest("POST", "/api/x"));
        assertThat(pd.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
        assertThat(pd.getProperties()).containsEntry("code", "error.numberTooLarge");
        verify(errors, never()).record(any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean());
    }
}
