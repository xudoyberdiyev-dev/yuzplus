package uz.yuzplus.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.UniqueCodes;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * Xodim bloklansa, «barcha filiallar» belgisi olinsa yoki seanslari tugatilsa — uning ochiq bildirishnomalar oqimi (SSE) ham
 * yopiladi: obuna paytidagi eski filial doirasi bilan signal olishda davom etmaydi. Boshqa xodimning oqimiga tegilmaydi.
 * {@code @Transactional} emas (Spring Session oʻz tranzaksiyasida).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class NotificationStreamSessionsIT {

    private static final String PASSWORD = "Sinov-parol-2026";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    @Autowired
    NotificationStream stream;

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

    private Cookie login(String login) throws Exception {
        MvcResult r = mvc.perform(post("/api/auth/login")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        for (String h : r.getResponse().getHeaders("Set-Cookie")) {
            if (h.startsWith("YUZPLUS_SESSION=")) {
                return new Cookie("YUZPLUS_SESSION", h.substring("YUZPLUS_SESSION=".length(), h.indexOf(';')));
            }
        }
        throw new AssertionError("sessiya yo'q");
    }

    private void open(long employeeId, boolean allBranches) throws Exception {
        TenantContext.runAs(Tenant.DEFAULT, () -> stream.subscribe(new Actor(employeeId, 1L, allBranches)));
        stream.awaitSent();
    }

    private int subscribers(long employeeId) throws Exception {
        stream.awaitSent();
        return TenantContext.callAs(Tenant.DEFAULT, () -> stream.subscribers(employeeId));
    }

    @Test
    void scopeChangeAndBlockCloseOpenStream() throws Exception {
        String dirLogin = "dir" + UniqueCodes.hex(6);
        employee(dirLogin, "DIRECTOR");
        long opId = employee("op" + UniqueCodes.hex(6), "OPERATOR");
        long otherId = employee("op" + UniqueCodes.hex(6), "OPERATOR");
        Cookie director = login(dirLogin);
        open(otherId, false);

        // «barcha filiallar» berilib, oqim ochilgan; belgi olib tashlansa — oqim yopiladi
        mvc.perform(post("/api/employees/" + opId + "/all-branches").with(csrf()).cookie(director)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}"))
                .andExpect(status().isOk());
        open(opId, true);
        assertThat(subscribers(opId)).isEqualTo(1);
        mvc.perform(post("/api/employees/" + opId + "/all-branches").with(csrf()).cookie(director)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
                .andExpect(status().isOk());
        assertThat(subscribers(opId)).isZero();

        // «Seanslarni tugatish»
        open(opId, false);
        mvc.perform(post("/api/employees/" + opId + "/end-sessions").with(csrf()).cookie(director)).andExpect(status().isOk());
        assertThat(subscribers(opId)).isZero();

        // bloklash
        open(opId, false);
        mvc.perform(post("/api/employees/" + opId + "/block").with(csrf()).cookie(director)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Sinov\"}"))
                .andExpect(status().isOk());
        assertThat(subscribers(opId)).isZero();

        // boshqa xodimning oqimi ochiq qoladi
        assertThat(subscribers(otherId)).isEqualTo(1);
    }
}
