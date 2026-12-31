package uz.yuzplus.identity.settings;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.util.UUID;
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
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.feature.Feature;
import uz.yuzplus.shared.feature.Features;

/** SA0-1: «Yangi imkoniyatlar» kaliti — standart oʻchiq, faqat Direktor yoqadi, audit, /me features, kalit ortidagi API. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class FeaturesIT {

    private static final String PASSWORD = "Sinov-parol-2026";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    @Autowired
    Features features;

    private Cookie loginAs(String role) throws Exception {
        return loginAs(role, null);
    }

    private Cookie loginAs(String role, Long branchId) throws Exception {
        String login = "st" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password, branch_id)
                SELECT :login, 'Sinov ' || :role, id, :hash, false, :branch FROM role WHERE code = :role""")
                .param("login", login)
                .param("hash", encoder.encode(PASSWORD))
                .param("role", role)
                .param("branch", branchId)
                .update();
        MvcResult r = mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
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

    @Test
    void newFeaturesSwitchIsOffByDefaultAndOnlyDirectorTogglesIt() throws Exception {
        Cookie director = loginAs("DIRECTOR");
        Cookie admin = loginAs("ADMIN");
        Cookie picker = loginAs("PICKER");
        try {
            mvc.perform(get("/api/settings/features").cookie(director))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[0].key").value("new_features"))
                    .andExpect(jsonPath("$[0].enabled").value(false));
            mvc.perform(get("/api/auth/me").cookie(director)).andExpect(jsonPath("$.features", not(hasItem("new_features"))));
            mvc.perform(get("/api/auth/me").cookie(director)).andExpect(jsonPath("$.modules", hasItem("mod_batch_expiry")))
                    .andExpect(jsonPath("$.term").value("dori"))
                    .andExpect(jsonPath("$.modules", not(hasItem("mod_tara"))));
            assertThat(features.isOn(Feature.NEW_FEATURES)).isFalse();
            assertThatThrownBy(() -> features.require(Feature.NEW_FEATURES)).isInstanceOf(YuzplusException.class);

            mvc.perform(get("/api/settings/features").cookie(picker)).andExpect(status().isForbidden());
            mvc.perform(put("/api/settings/features/new_features").with(csrf()).cookie(admin).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"enabled\":true}")).andExpect(status().isForbidden());
            mvc.perform(put("/api/settings/features/nope").with(csrf()).cookie(director).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"enabled\":true}")).andExpect(status().isNotFound());

            mvc.perform(put("/api/settings/features/new_features").with(csrf()).cookie(director).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"enabled\":true}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[0].enabled").value(true))
                    .andExpect(jsonPath("$[0].updatedBy").value("Sinov DIRECTOR"));
            mvc.perform(get("/api/auth/me").cookie(director)).andExpect(jsonPath("$.features", hasItem("new_features")));
            assertThat(features.isOn(Feature.NEW_FEATURES)).isTrue();
            assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE action = 'settings.feature' AND entity_id = 'new_features'")
                    .query(Long.class).single()).isPositive();
        } finally {
            jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update();
        }
    }
}
