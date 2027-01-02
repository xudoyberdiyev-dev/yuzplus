package uz.yuzplus.shared.error;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

/** P4: kutilmagan xato jurnalga yoziladi (4xx va YuzplusException — yo'q); Telegram xulosasida shaxsiy maʼlumot yo'q, ID'lar yashiriladi. */
class SystemErrorsTest {

    @Test
    void unexpectedErrorIsRecorded() {
        SystemErrors errors = mock(SystemErrors.class);
        GlobalExceptionHandler handler = new GlobalExceptionHandler(new StaticMessageSource(), errors);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/orders/15/pick/start");
        IllegalStateException e = new IllegalStateException("kutilmagan");

        assertThat(handler.unexpected(e, request).getStatus()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR.value());
        verify(errors).record(eq("POST"), eq("/api/orders/{id}/pick/start"), eq(e), eq(false));
    }

    @Test
    void recordedPathHasNoOneTimeLinkValue() {
        SystemErrors errors = mock(SystemErrors.class);
        GlobalExceptionHandler handler = new GlobalExceptionHandler(new StaticMessageSource(), errors);
        IllegalStateException e = new IllegalStateException("kutilmagan");
        handler.unexpected(e, new MockHttpServletRequest("POST", "/api/platform/invite/abcSECRET123/accept"));
        verify(errors).record(eq("POST"), eq("/api/platform/invite/{id}/accept"), eq(e), eq(false));
    }

    /** Jurnalga yoʻl andozasi yoziladi: soʻrov qismi, segment parametri, raqam/UUID/token yoʻq — takrorlar birlashadi. */
    @Test
    void recordedPathIsTemplate() {
        SystemErrors errors = mock(SystemErrors.class);
        GlobalExceptionHandler handler = new GlobalExceptionHandler(new StaticMessageSource(), errors);
        IllegalStateException e = new IllegalStateException("kutilmagan");
        MockHttpServletRequest request = new MockHttpServletRequest("GET",
                "/api/customers/3f2b6c1e-8a4d-4f7e-9b2a-1c3d5e7f9a0b/docs/AbCdEf0123456789xyz;jsessionid=S1");
        request.setQueryString("phone=998901234567&token=t");
        handler.unexpected(e, request);
        verify(errors).record(eq("GET"), eq("/api/customers/{id}/docs/{id}"), eq(e), eq(false));
    }

    /** Kirgan foydalanuvchi (soʻrovda principal) — {@code authenticated=true}, chegarasiz yoziladi. */
    @Test
    void authenticatedRequestIsMarked() {
        SystemErrors errors = mock(SystemErrors.class);
        GlobalExceptionHandler handler = new GlobalExceptionHandler(new StaticMessageSource(), errors);
        IllegalStateException e = new IllegalStateException("kutilmagan");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/orders/7");
        request.setUserPrincipal(() -> "operator");
        handler.unexpected(e, request);
        verify(errors).record(eq("GET"), eq("/api/orders/{id}"), eq(e), eq(true));
    }

    @Test
    void clientErrorsAreNotRecorded() {
        SystemErrors errors = mock(SystemErrors.class);
        GlobalExceptionHandler handler = new GlobalExceptionHandler(new StaticMessageSource(), errors);
        handler.unexpected(new ResponseStatusException(HttpStatus.NOT_FOUND), new MockHttpServletRequest("GET", "/api/yoq"));
        verify(errors, never()).record(any(), any(), any(), anyBoolean());
    }

    @Test
    void summaryHasCountsTypesAndMaskedIds() {
        var s = new SystemErrors.SystemErrorStatus(Instant.now(), 3, 5, 0,
                List.of(new SystemErrors.SystemErrorGroup("java.lang.IllegalStateException", "/api/orders/15/pick/start", 2),
                        new SystemErrors.SystemErrorGroup("org.springframework.dao.DataIntegrityViolationException", "/api/receipts", 1)),
                List.of());
        String text = SystemErrors.summaryText(s);
        assertThat(text).startsWith("⚠️ 100+: oxirgi 24 soatda 3 ta server xatosi (7 kunda 5).")
                .contains("• 2 × IllegalStateException — /api/orders/{id}/pick/start")
                .contains("• 1 × DataIntegrityViolationException — /api/receipts")
                .doesNotContain("/15/")
                .doesNotContain("Kirishsiz");
    }

    @Test
    void summaryShowsAnonymousSeparately() {
        var s = new SystemErrors.SystemErrorStatus(Instant.now(), 0, 0, 240, List.of(), List.of());
        assertThat(SystemErrors.summaryText(s)).contains("Kirishsiz soʻrovlarda: 240 ta urinish").doesNotContain("1-kompaniya");
        assertThat(SystemErrors.summaryText(s, true)).startsWith("⚠️ 100+ (kompaniyasiz — platforma jurnali): ")
                .contains("240 ta urinish").contains("Platforma holati");
    }

    /** XV-12: xom xato matni (SQL boʻlagi, STIR/telefon) saqlanmaydi — faqat tur, SQLState, cheklov nomi, kod joyi. */
    @Test
    void storedMessageHasNoRawText() {
        var sql = new java.sql.SQLException(
                "ERROR: duplicate key value violates unique constraint \"counterparty_tin_key\" Detail: Key (tin)=(123456789) already exists.",
                "23505");
        var e = new org.springframework.dao.DataIntegrityViolationException("could not execute statement [insert into counterparty ... +998901234567]", sql);
        String safe = SystemErrors.safeMessage(e);
        assertThat(safe).contains("java.sql.SQLException", "SQLState 23505", "constraint counterparty_tin_key")
                .doesNotContain("123456789", "+998901234567", "insert into");
        assertThat(SystemErrors.safeMessage(new IllegalStateException("mijoz telefoni +998901234567")))
                .startsWith("java.lang.IllegalStateException").doesNotContain("+998");
    }
}
