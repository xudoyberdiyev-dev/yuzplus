package uz.yuzplus.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.UniqueCodes;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.LiveSessionCheck;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * Hodisa yubormaydigan yoʻllar: veb-seans oʻchirilsa (xodimning oʻzi «boshqalarini tugatish», oʻz parolini almashtirish, boshqa
 * kompaniyadagi seanslarni oʻchirish) yoki rol ruxsatlari versiyasi oshsa (rol doirasi/holati) — keyingi heartbeat
 * tekshiruvida ochiq oqim yopiladi. Kompaniya faol boʻlmasa ham. Boshqa xodimning oqimi ochiq qoladi.
 * {@code @Transactional} emas (Spring Session oʻz tranzaksiyasida).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class NotificationStreamSessionCheckIT {

    private static final String PASSWORD = "Sinov-parol-2026";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    @Autowired
    NotificationStream stream;

    @Autowired
    LiveSessionCheck check;

    private long employee(String login, String role) {
        return jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                SELECT :login, 'Sinov ' || :login, id, :hash, false FROM role WHERE code = :role RETURNING id""")
                .param("login", login)
                .param("hash", encoder.encode(PASSWORD))
                .param("role", role)
                .query(Long.class)
                .single();
    }

    /** Kirish → shu xodimning yangi seansi id si. */
    private String login(String login) throws Exception {
        mvc.perform(post("/api/auth/login")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk());
        return TenantContext.callPlatform(() -> jdbc.sql(
                        "SELECT session_id FROM platform.spring_session WHERE principal_name = :l ORDER BY creation_time DESC LIMIT 1")
                .param("l", login).query(String.class).single());
    }

    private void open(long employeeId, String sessionId) throws Exception {
        TenantContext.runAs(Tenant.DEFAULT, () -> {
            MockHttpServletRequest request = new MockHttpServletRequest();
            request.setSession(new MockHttpSession(null, sessionId));
            LiveSessionCheck.Ticket ticket = check.capture(request, employeeId).orElseThrow();
            stream.subscribe(new Actor(employeeId, 1L, false), ticket);
        });
        stream.awaitSent();
    }

    private String mobileToken(String login) throws Exception {
        String json = mvc.perform(post("/api/mobile/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\",\"device\":\"Sinov telefon\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(json, "$.token");
    }

    private int subscribers(Tenant tenant, long employeeId) throws Exception {
        stream.awaitSent();
        return TenantContext.callAs(tenant, () -> stream.subscribers(employeeId));
    }

    @Test
    void deletedSessionOrBumpedRoleClosesOnlyThatStream() throws Exception {
        String aLogin = "op" + UniqueCodes.hex(6);
        String bLogin = "op" + UniqueCodes.hex(6);
        String cLogin = "dir" + UniqueCodes.hex(6);
        long a = employee(aLogin, "OPERATOR");
        long b = employee(bLogin, "OPERATOR");
        long c = employee(cLogin, "DIRECTOR");
        String aSid = login(aLogin);
        open(a, aSid);
        open(b, login(bLogin));
        open(c, login(cLogin));

        // hech narsa oʻzgarmagan — hammasi ochiq
        stream.verifySessions();
        assertThat(subscribers(Tenant.DEFAULT, a)).isEqualTo(1);
        assertThat(subscribers(Tenant.DEFAULT, b)).isEqualTo(1);
        assertThat(subscribers(Tenant.DEFAULT, c)).isEqualTo(1);

        // seans oʻchirildi (hodisasiz yoʻl) — faqat A yopiladi
        TenantContext.runPlatform(() -> jdbc.sql("DELETE FROM platform.spring_session WHERE session_id = :s").param("s", aSid).update());
        stream.verifySessions();
        assertThat(subscribers(Tenant.DEFAULT, a)).isZero();
        assertThat(subscribers(Tenant.DEFAULT, b)).isEqualTo(1);
        assertThat(subscribers(Tenant.DEFAULT, c)).isEqualTo(1);

        // rol doirasi oʻzgardi (perm_version oshdi) — OPERATOR dagi B yopiladi, DIRECTOR dagi C ochiq
        jdbc.sql("UPDATE role SET perm_version = perm_version + 1 WHERE code = 'OPERATOR'").update();
        stream.verifySessions();
        assertThat(subscribers(Tenant.DEFAULT, b)).isZero();
        assertThat(subscribers(Tenant.DEFAULT, c)).isEqualTo(1);

        // xodimning oʻz paroli almashdi (hodisasiz) — C yopiladi
        jdbc.sql("UPDATE employee SET password_hash = :h WHERE id = :id").param("h", encoder.encode("Boshqa-parol-2026")).param("id", c)
                .update();
        stream.verifySessions();
        assertThat(subscribers(Tenant.DEFAULT, c)).isZero();
    }

    @Test
    void inactiveCompanyStreamIsClosed() throws Exception {
        Tenant gone = new Tenant(987_654, Tenant.schemaFor(987_654));
        TenantContext.runAs(gone, () -> stream.subscribe(new Actor(5L, 1L, false),
                new LiveSessionCheck.Ticket(gone.companyId(), 5L, "yoq-seans", null, "iz")));
        stream.awaitSent();
        assertThat(subscribers(gone, 5L)).isEqualTo(1);
        stream.verifySessions();
        assertThat(subscribers(gone, 5L)).isZero();
    }

    /** Bekor qilingan mobil token bilan ochilgan oqim keyingi tekshiruvda yopiladi; shu xodimning boshqa tokeni ochiq qoladi. */
    @Test
    void revokedMobileTokenClosesItsStream() throws Exception {
        String login = "dr" + UniqueCodes.hex(6);
        long driver = employee(login, "DRIVER");
        String phone1 = mobileToken(login);
        String phone2 = mobileToken(login);
        for (String token : java.util.List.of(phone1, phone2)) {
            TenantContext.runAs(Tenant.DEFAULT, () -> {
                MockHttpServletRequest request = new MockHttpServletRequest();
                request.addHeader("Authorization", "Bearer " + token);
                LiveSessionCheck.Ticket ticket = check.capture(request, driver).orElseThrow();
                assertThat(ticket.tokenHash()).isNotNull();
                assertThat(ticket.sessionId()).isNull();
                stream.subscribe(new Actor(driver, 1L, false), ticket);
            });
        }
        stream.verifySessions();
        assertThat(subscribers(Tenant.DEFAULT, driver)).isEqualTo(2);

        mvc.perform(post("/api/mobile/auth/logout").header("Authorization", "Bearer " + phone1)).andExpect(status().isNoContent());
        stream.verifySessions();
        assertThat(subscribers(Tenant.DEFAULT, driver)).isEqualTo(1);
    }

    /** Bitta kompaniyani tekshirib boʻlmasa (sxemasi yoʻq) — uning oqimi ochiq qoladi, boshqa kompaniyadagi eskirgan oqim baribir yopiladi. */
    @Test
    void brokenCompanyDoesNotBlockOthers() throws Exception {
        long id = UniqueCodes.nextInt(8_700_000, 8_799_999);
        Tenant broken = new Tenant(id, Tenant.schemaFor(id));
        jdbc.sql("INSERT INTO platform.company (id, name, schema_name, status) VALUES (:i, 'Sxemasiz', :s, 'ACTIVE')")
                .param("i", id).param("s", broken.schema()).update();
        try {
            long gone = 900_000_000L + UniqueCodes.nextInt(0, 99_999);
            TenantContext.runAs(broken, () -> stream.subscribe(new Actor(7L, 1L, false),
                    new LiveSessionCheck.Ticket(broken.companyId(), 7L, "yoq-seans", null, "iz")));
            TenantContext.runAs(Tenant.DEFAULT, () -> stream.subscribe(new Actor(gone, 1L, false),
                    new LiveSessionCheck.Ticket(Tenant.DEFAULT.companyId(), gone, "yoq-seans-" + gone, null, "iz")));
            stream.awaitSent();
            assertThat(subscribers(broken, 7L)).isEqualTo(1);
            assertThat(subscribers(Tenant.DEFAULT, gone)).isEqualTo(1);

            stream.verifySessions();
            assertThat(subscribers(broken, 7L)).isEqualTo(1);
            assertThat(subscribers(Tenant.DEFAULT, gone)).isZero();
        } finally {
            TenantContext.runAs(broken, () -> stream.close(new NotificationStream.Key(broken.companyId(), 7L)));
            jdbc.sql("DELETE FROM platform.company WHERE id = :i").param("i", id).update();
        }
    }
}
