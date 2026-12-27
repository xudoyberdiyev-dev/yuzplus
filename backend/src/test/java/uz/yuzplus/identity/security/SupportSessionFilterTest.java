package uz.yuzplus.identity.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.servlet.FilterChain;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.web.servlet.HandlerExceptionResolver;
import uz.yuzplus.identity.company.SupportAccess;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;

/** SA5-2: audit uchun API guruhi — raqamli id va uzun tokenlar yoziladi emas. */
class SupportSessionFilterTest {

    @Test
    void groupDropsIdsAndLongSegments() {
        assertThat(SupportSessionFilter.group("/api/sales/orders/123/lines")).isEqualTo("sales/orders");
        assertThat(SupportSessionFilter.group("/api/support/tickets")).isEqualTo("support/tickets");
        assertThat(SupportSessionFilter.group("/api/42/x")).isEqualTo("x");
        assertThat(SupportSessionFilter.group("/api/auth/" + "a".repeat(50))).isEqualTo("auth");
        assertThat(SupportSessionFilter.group("/api/")).isEqualTo("-");
        assertThat(SupportSessionFilter.group("/api/a b/c")).isEqualTo("a_b/c");
    }

    @Test
    void pathIsDecodedAndNormalised() {
        assertThat(path("/api/notifications/str%65am")).isEqualTo(SupportSessionFilter.STREAM);
        assertThat(path("/api/notifications/stream;jsessionid=1")).isEqualTo(SupportSessionFilter.STREAM);
        assertThat(path("/api//notifications//stream/")).isEqualTo(SupportSessionFilter.STREAM);
        assertThat(path("/api/auth/support%2Dsession")).isEqualTo(SecurityConfig.SUPPORT_REDEEM);
        assertThat(SupportSessionFilter.normalize("")).isEqualTo("/");
    }

    @Test
    void exportsAndDownloadsRecognised() {
        assertThat(SupportSessionFilter.isExport("/api/reports/sales/export")).isTrue();
        assertThat(SupportSessionFilter.isExport("/api/company/legal/5/pdf")).isTrue();
        assertThat(SupportSessionFilter.isExport("/api/files/hisobot.XLSX")).isTrue();
        assertThat(SupportSessionFilter.isExport("/api/reports/sales")).isFalse();
        assertThat(SupportSessionFilter.isExport("/api/exports")).isFalse();
    }

    private static String path(String uri) {
        MockHttpServletRequest r = new MockHttpServletRequest("GET", uri);
        return SupportSessionFilter.pathOf(r);
    }

    @Test
    void privateMessagesExceptDocumentComments() {
        assertThat(SupportSessionFilter.isPrivateMessages("/api/messages")).isTrue();
        assertThat(SupportSessionFilter.isPrivateMessages("/api/messages/threads")).isTrue();
        assertThat(SupportSessionFilter.isPrivateMessages("/api/messages/threads/7")).isTrue();
        assertThat(SupportSessionFilter.isPrivateMessages("/api/messages/search")).isTrue();
        assertThat(SupportSessionFilter.isPrivateMessages("/api/messages/unread")).isTrue();
        assertThat(SupportSessionFilter.isPrivateMessages("/api/messages/15/reads")).isTrue();
        assertThat(SupportSessionFilter.isPrivateMessages("/api/messages/files/3")).isTrue();
        assertThat(SupportSessionFilter.isPrivateMessages("/api/messages/docs/sales_order/5/comments")).isFalse();
        assertThat(SupportSessionFilter.isPrivateMessages("/api/messages/docs/sales_order/5/count")).isFalse();
        assertThat(SupportSessionFilter.isPrivateMessages("/api/messages/doc-cards")).isFalse();
        assertThat(SupportSessionFilter.isPrivateMessages("/api/messagesx")).isFalse();
        assertThat(SupportSessionFilter.isPrivateMessages("/api/sales/orders")).isFalse();
        // kodlangan yoʻl ham normallashtiriladi
        assertThat(SupportSessionFilter.isPrivateMessages(path("/api/m%65ssages/threads"))).isTrue();
    }

    @Test
    void downloadsRecognisedByResponse() {
        assertThat(SupportSessionFilter.isDownload(200, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", null)).isTrue();
        assertThat(SupportSessionFilter.isDownload(200, "image/jpeg", null)).isTrue();
        assertThat(SupportSessionFilter.isDownload(200, "application/zip", null)).isTrue();
        assertThat(SupportSessionFilter.isDownload(200, "application/json", "attachment; filename=\"a.json\"")).isTrue();
        assertThat(SupportSessionFilter.isDownload(200, "application/json;charset=UTF-8", null)).isFalse();
        assertThat(SupportSessionFilter.isDownload(200, "application/problem+json", null)).isFalse();
        assertThat(SupportSessionFilter.isDownload(200, "text/event-stream", null)).isFalse();
        assertThat(SupportSessionFilter.isDownload(204, null, null)).isFalse();
        assertThat(SupportSessionFilter.isDownload(404, "text/html", null)).isFalse();
        assertThat(SupportSessionFilter.isDownload(200, null, null)).isFalse();
    }

    @Test
    void lowercaseMethodIsNotSafe() throws Exception {
        Fixture f = new Fixture();
        f.run("get", "/api/sales/orders", (rq, rs) -> {});
        assertThat(f.chained.get()).isZero();
        verify(f.resolver).resolveException(any(), any(), any(),
                argThat(e -> e instanceof YuzplusException y && "supportAccess.readOnly".equals(y.getMessage())));
        verify(f.access).record(any(), eq("get"), anyString(), anyString(), anyBoolean(), eq(true), eq(false), any());
    }

    @Test
    void privateMessagesRejectedDocumentCommentsPass() throws Exception {
        Fixture f = new Fixture();
        f.run("GET", "/api/messages/threads", (rq, rs) -> {});
        assertThat(f.chained.get()).isZero();
        verify(f.resolver).resolveException(any(), any(), any(),
                argThat(e -> e instanceof YuzplusException y && "supportAccess.privateMessages".equals(y.getMessage())));
        f.run("GET", "/api/messages/docs/sales_order/5/comments", (rq, rs) -> rs.setContentType("application/json"));
        assertThat(f.chained.get()).isEqualTo(1);
    }

    @Test
    void everyDownloadAuditedByResponseHeaders() throws Exception {
        Fixture f = new Fixture();
        for (int i = 0; i < 2; i++) {
            f.run("GET", "/api/invoice-tasks/files/9", (rq, rs) -> {
                rs.setContentType("application/pdf");
                rs.setHeader("Content-Disposition", "inline; filename=\"f.pdf\"");
            });
        }
        f.run("GET", "/api/invoice-tasks", (rq, rs) -> rs.setContentType("application/json"));
        assertThat(f.chained.get()).isEqualTo(3);
        verify(f.access, times(2)).record(any(), eq("GET"), eq("/api/invoice-tasks/files/9"), anyString(), anyBoolean(), eq(false),
                eq(true), any());
        verify(f.access, never()).record(any(), anyString(), eq("/api/invoice-tasks"), anyString(), anyBoolean(), anyBoolean(), eq(true),
                any());
    }

    private interface Handler {
        void handle(MockHttpServletRequest request, MockHttpServletResponse response) throws Exception;
    }

    /** Ochiq seans: {@link SupportAccess#check} har doim yaroqli, sessiyada seans id si. */
    private static final class Fixture {
        final SupportAccess access = mock(SupportAccess.class);
        final HandlerExceptionResolver resolver = mock(HandlerExceptionResolver.class);
        final SupportSessionFilter filter = new SupportSessionFilter(access, resolver);
        final MockHttpSession session = new MockHttpSession();
        final AtomicInteger chained = new AtomicInteger();

        Fixture() {
            session.setAttribute(SupportAccess.SESSION_ATTR, 5L);
            when(access.check(anyLong(), anyLong(), any())).thenReturn(Optional.of(
                    new SupportAccess.Live(5L, Tenant.DEFAULT.companyId(), 1L, "Yordam", Instant.now().plusSeconds(600))));
        }

        void run(String method, String uri, Handler handler) throws Exception {
            MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
            request.setSession(session);
            MockHttpServletResponse response = new MockHttpServletResponse();
            FilterChain chain = (rq, rs) -> {
                chained.incrementAndGet();
                try {
                    handler.handle((MockHttpServletRequest) rq, (MockHttpServletResponse) rs);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            };
            TenantContext.callAs(Tenant.DEFAULT, () -> {
                try {
                    filter.doFilter(request, response, chain);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
                return null;
            });
        }
    }
}
