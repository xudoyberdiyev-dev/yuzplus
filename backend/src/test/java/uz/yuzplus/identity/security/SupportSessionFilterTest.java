package uz.yuzplus.identity.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.HandlerMapping;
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
        verify(f.access, times(2)).audit(any(), eq("GET"), eq("/api/invoice-tasks/files/9"), anyString(), eq(false), eq(true), any());
        verify(f.access, never()).audit(any(), anyString(), eq("/api/invoice-tasks"), anyString(), anyBoolean(), eq(true), any());
        verify(f.access, times(3)).count(any(), eq(false));
    }

    @Test
    void groupsOnlyFromMatchedHandlersWithSuccess() throws Exception {
        Fixture f = new Fixture();
        // mavjud boʻlmagan yoʻllar (404, handler naqshisiz) — guruh hosil qilmaydi va toʻplamni toʻldirmaydi
        for (int i = 0; i < 201; i++) {
            f.run("GET", "/api/soxta" + i + "/yol", (rq, rs) -> rs.setStatus(404));
        }
        // 200, lekin naqsh yoʻq — ham guruh emas
        f.run("GET", "/api/soxta/ok", (rq, rs) -> rs.setStatus(200));
        verify(f.access, never()).audit(any(), anyString(), anyString(), anyString(), anyBoolean(), eq(false), any());
        // mavjud roʻyxat — koʻrish yozuvi (guruh naqshdan, «{id}» siz)
        f.run("GET", "/api/clients/7", (rq, rs) -> rq.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/clients/{id}"));
        f.run("GET", "/api/clients", (rq, rs) -> rq.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/clients"));
        verify(f.access, times(1)).audit(any(), eq("GET"), eq("/api/clients/7"), eq("clients"), eq(false), eq(false), any());
        verify(f.access, never()).audit(any(), eq("GET"), eq("/api/clients"), anyString(), anyBoolean(), anyBoolean(), any());
        // muvaffaqiyatsiz javob — guruh yozilmaydi
        f.run("GET", "/api/stock/1", (rq, rs) -> {
            rq.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/stock/{id}");
            rs.setStatus(404);
        });
        verify(f.access, never()).audit(any(), anyString(), eq("/api/stock/1"), anyString(), anyBoolean(), anyBoolean(), any());
    }

    @Test
    void fullGroupSetStillAuditsEveryNewGroupRequest() throws Exception {
        Fixture f = new Fixture();
        java.util.Set<String> full = new java.util.HashSet<>();
        for (int i = 0; i < 200; i++) {
            full.add("g" + i);
        }
        f.session.setAttribute(SupportAccess.GROUPS_ATTR, full);
        for (int i = 0; i < 2; i++) {
            f.run("GET", "/api/clients", (rq, rs) -> rq.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/clients"));
        }
        verify(f.access, times(2)).audit(any(), eq("GET"), eq("/api/clients"), eq("clients"), eq(false), eq(false), any());
    }

    @Test
    void downloadNotSentWhenAuditFails() throws Exception {
        Fixture f = new Fixture();
        doThrow(new IllegalStateException("audit")).when(f.access).audit(any(), anyString(), anyString(), anyString(), anyBoolean(),
                eq(true), any());
        MockHttpServletResponse r = f.run("GET", "/api/invoice-tasks/files/9", (rq, rs) -> {
            rs.setContentType("application/pdf");
            rs.setHeader("Content-Disposition", "inline; filename=\"f.pdf\"");
            rs.getOutputStream().write(new byte[] {1, 2, 3});
        });
        assertThat(f.failure).isNotNull();
        assertThat(r.getContentAsByteArray()).isEmpty();
        assertThat(r.getHeader("Content-Disposition")).isNull();
        // maʼlum eksport — audit controllerdan oldin; yozilmasa controller chaqirilmaydi
        f.chained.set(0);
        f.run("GET", "/api/reports/sales/export", (rq, rs) -> rs.getOutputStream().write(1));
        assertThat(f.chained.get()).isZero();
        verify(f.resolver).resolveException(any(), any(), any(), argThat(e -> e instanceof IllegalStateException));
    }

    @Test
    void viewAuditFailureKeepsResponse() throws Exception {
        Fixture f = new Fixture();
        doThrow(new IllegalStateException("audit")).when(f.access).audit(any(), anyString(), anyString(), anyString(), anyBoolean(),
                anyBoolean(), any());
        MockHttpServletResponse r = f.run("GET", "/api/clients", (rq, rs) -> {
            rq.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/clients");
            rs.setContentType("application/json");
            rs.getWriter().write("{\"items\":[]}");
        });
        assertThat(f.failure).isNull();
        assertThat(r.getStatus()).isEqualTo(200);
        assertThat(r.getContentAsString()).isEqualTo("{\"items\":[]}");
    }

    private interface Handler {
        void handle(HttpServletRequest request, HttpServletResponse response) throws Exception;
    }

    /** Ochiq seans: {@link SupportAccess#check} har doim yaroqli, sessiyada seans id si. */
    private static final class Fixture {
        final SupportAccess access = mock(SupportAccess.class);
        final HandlerExceptionResolver resolver = mock(HandlerExceptionResolver.class);
        final SupportSessionFilter filter = new SupportSessionFilter(access, resolver);
        final MockHttpSession session = new MockHttpSession();
        final AtomicInteger chained = new AtomicInteger();
        Throwable failure;

        Fixture() {
            session.setAttribute(SupportAccess.SESSION_ATTR, 5L);
            when(access.check(anyLong(), anyLong(), any())).thenReturn(Optional.of(
                    new SupportAccess.Live(5L, Tenant.DEFAULT.companyId(), 1L, "Yordam", Instant.now().plusSeconds(600))));
        }

        MockHttpServletResponse run(String method, String uri, Handler handler) throws Exception {
            failure = null;
            MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
            request.setSession(session);
            MockHttpServletResponse response = new MockHttpServletResponse();
            FilterChain chain = (rq, rs) -> {
                chained.incrementAndGet();
                try {
                    handler.handle((HttpServletRequest) rq, (HttpServletResponse) rs);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            };
            TenantContext.callAs(Tenant.DEFAULT, () -> {
                try {
                    filter.doFilter(request, response, chain);
                } catch (Exception e) {
                    failure = e;
                }
                return null;
            });
            return response;
        }
    }
}
