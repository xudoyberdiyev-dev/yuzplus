package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.sql.ResultSet;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.feature.Features;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.tenant.PlatformDirectory;
import uz.yuzplus.shared.tenant.Tenant;

/**
 * {@link SupportAccess#end} xato tarmoqlari: seans topilmasa / allaqachon yopilgan boʻlsa — hech narsa yozilmaydi; kompaniyalar
 * roʻyxati xatosi yoki toʻxtatilgan kompaniya — seans yopilgan, platforma auditi bor, kompaniya auditi yoʻq va chaqiruvchiga
 * (chiqish / almashtirish) istisno chiqmaydi; platforma auditi yiqilsa — xato chaqiruvchiga uzatiladi.
 */
class SupportAccessEndTest {

    private static final long SESSION = 41L;
    private static final long COMPANY = 7L;
    private static final long ACCOUNT = 3L;
    private static final String IP = "10.0.0.1";

    private final JdbcClient jdbc = mock(JdbcClient.class);
    private final JdbcClient.StatementSpec spec = mock(JdbcClient.StatementSpec.class);
    private final PlatformAdmins admins = mock(PlatformAdmins.class);
    private final AuditLog audit = mock(AuditLog.class);
    private final PlatformDirectory directory = mock(PlatformDirectory.class);
    private final SupportAccess access = new SupportAccess(jdbc, new TransactionTemplate(mock(PlatformTransactionManager.class)), admins,
            audit, mock(Features.class), directory);

    @BeforeEach
    void statement() {
        when(jdbc.sql(anyString())).thenReturn(spec);
        when(spec.param(anyString(), any())).thenReturn(spec);
    }

    /** UPDATE … RETURNING natijasi: {@code closed} — seans shu chaqiruvda yopildi (qator qaytdi). */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private void updateReturns(boolean closed) throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getLong(1)).thenReturn(COMPANY);
        when(rs.getLong(2)).thenReturn(ACCOUNT);
        when(rs.getInt(3)).thenReturn(5);
        when(rs.getInt(4)).thenReturn(1);
        doAnswer(inv -> {
            RowMapper<?> mapper = inv.getArgument(0);
            Optional<Object> row = closed ? Optional.of((Object) mapper.mapRow(rs, 0)) : Optional.empty();
            return mock(JdbcClient.MappedQuerySpec.class,
                    call -> "optional".equals(call.getMethod().getName()) ? row : Mockito.RETURNS_DEFAULTS.answer(call));
        }).when(spec).query(any(RowMapper.class));
    }

    @Test
    void unknownOrAlreadyEndedSessionWritesNothing() throws Exception {
        updateReturns(false);
        assertThatCode(() -> access.end(SESSION, "LOGOUT", IP)).doesNotThrowAnyException();
        verifyNoInteractions(admins, audit, directory);
    }

    @Test
    void companyListFailureKeepsPlatformAuditAndDoesNotThrow() throws Exception {
        updateReturns(true);
        when(directory.activeById(COMPANY)).thenThrow(new IllegalStateException("kompaniyalar roʻyxati nomaʼlum"));
        assertThatCode(() -> access.end(SESSION, "LOGOUT", IP)).doesNotThrowAnyException();
        verify(admins).audit(eq(ACCOUNT), eq("supportAccess.end"), eq(COMPANY), anyMap(), eq(IP));
        verify(audit, never()).record(any(AuditEntry.class), any());
        verify(audit, never()).record(any(AuditEntry.class));
    }

    @Test
    void suspendedCompanyGetsNoCompanyAudit() throws Exception {
        updateReturns(true);
        when(directory.activeById(COMPANY)).thenReturn(Optional.empty());
        assertThatCode(() -> access.end(SESSION, "REVOKED", IP)).doesNotThrowAnyException();
        verify(admins).audit(eq(ACCOUNT), eq("supportAccess.end"), eq(COMPANY), anyMap(), eq(IP));
        verify(audit, never()).record(any(AuditEntry.class), any());
    }

    @Test
    void activeCompanyGetsBothAudits() throws Exception {
        updateReturns(true);
        when(directory.activeById(COMPANY)).thenReturn(Optional.of(new Tenant(COMPANY, Tenant.schemaFor(COMPANY))));
        access.end(SESSION, "REVOKED", IP);
        verify(admins).audit(eq(ACCOUNT), eq("supportAccess.end"), eq(COMPANY), anyMap(), eq(IP));
        verify(audit).record(any(AuditEntry.class), (Actor) isNull());
    }

    /** Platforma auditi yozilmasa — seans yopilgan (alohida tranzaksiya), xato yashirilmaydi; kompaniya auditiga oʻtilmaydi. */
    @Test
    void platformAuditFailurePropagates() throws Exception {
        updateReturns(true);
        doThrow(new IllegalStateException("platforma auditi")).when(admins)
                .audit(eq(ACCOUNT), eq("supportAccess.end"), eq(COMPANY), anyMap(), eq(IP));
        assertThatThrownBy(() -> access.end(SESSION, "LOGOUT", IP))
                .isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(directory, audit);
    }
}
