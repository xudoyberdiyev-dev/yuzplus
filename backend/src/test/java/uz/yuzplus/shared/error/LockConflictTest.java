package uz.yuzplus.shared.error;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import jakarta.persistence.LockTimeoutException;
import jakarta.persistence.OptimisticLockException;
import jakarta.persistence.PessimisticLockException;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.orm.ObjectOptimisticLockingFailureException;

/** Bazadagi qulf toʻqnashuvi (deadlock, serializatsiya, qulf kutish vaqti) — 500 emas, 409 «qayta urining». */
class LockConflictTest {

    @Test
    void springPessimisticHierarchyIsLockConflict() {
        assertThat(GlobalExceptionHandler.lockConflict(new CannotAcquireLockException("x"))).isTrue();
        assertThat(GlobalExceptionHandler.lockConflict(new PessimisticLockingFailureException("x"))).isTrue();
        assertThat(GlobalExceptionHandler.lockConflict(new RuntimeException(new PessimisticLockException("x")))).isTrue();
        assertThat(GlobalExceptionHandler.lockConflict(new LockTimeoutException("x"))).isTrue();
    }

    @Test
    void postgresSqlStatesAnywhereInCauseChain() {
        for (String state : new String[] {"40P01", "40001", "55P03"}) {
            // masalan, Spring tarjima qilmagan (umumiy ConcurrencyFailureException yoki boshqa oʻram) holat — ichki sabab koʻriladi
            assertThat(GlobalExceptionHandler.lockConflict(new ConcurrencyFailureException("x", new SQLException("lock", state)))).as(state).isTrue();
            assertThat(GlobalExceptionHandler.lockConflict(new IllegalStateException(new RuntimeException(new SQLException("lock", state))))).as(state)
                    .isTrue();
        }
    }

    @Test
    void optimisticLockAndOtherErrorsAreNotLockConflict() {
        // @Version xatosi ishlovi oʻzgarmaydi
        assertThat(GlobalExceptionHandler.lockConflict(new ObjectOptimisticLockingFailureException(Object.class, 1L))).isFalse();
        assertThat(GlobalExceptionHandler.lockConflict(new RuntimeException(new OptimisticLockException("x")))).isFalse();
        assertThat(GlobalExceptionHandler.lockConflict(new ConcurrencyFailureException("x"))).isFalse();
        assertThat(GlobalExceptionHandler.lockConflict(new DataIntegrityViolationException("x", new SQLException("unique", "23505")))).isFalse();
        assertThat(GlobalExceptionHandler.lockConflict(new SQLException("no state"))).isFalse();
        assertThat(GlobalExceptionHandler.lockConflict(new IllegalStateException("boshqa"))).isFalse();
    }

    @Test
    void handlerAnswers409WithLockConflictCodeAndDoesNotRecordSystemError() {
        SystemErrors errors = mock(SystemErrors.class);
        StaticMessageSource messages = new StaticMessageSource();
        messages.setUseCodeAsDefaultMessage(true);
        GlobalExceptionHandler handler = new GlobalExceptionHandler(messages, errors);
        var pd = handler.unexpected(new CannotAcquireLockException("x", new SQLException("deadlock detected", "40P01")),
                new MockHttpServletRequest("POST", "/api/x"));
        assertThat(pd.getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
        assertThat(pd.getProperties()).containsEntry("code", GlobalExceptionHandler.LOCK_CONFLICT);
        verify(errors, never()).record(any(), any(), any(), anyBoolean());
    }

    @Test
    void optimisticLockStillGoesToUnexpected() {
        SystemErrors errors = mock(SystemErrors.class);
        StaticMessageSource messages = new StaticMessageSource();
        messages.setUseCodeAsDefaultMessage(true);
        GlobalExceptionHandler handler = new GlobalExceptionHandler(messages, errors);
        var pd = handler.unexpected(new ObjectOptimisticLockingFailureException(Object.class, 1L), new MockHttpServletRequest("POST", "/api/x"));
        assertThat(pd.getStatus()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR.value());
    }
}
