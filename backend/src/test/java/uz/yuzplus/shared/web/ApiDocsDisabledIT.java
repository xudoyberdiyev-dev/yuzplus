package uz.yuzplus.shared.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import uz.yuzplus.TestcontainersConfig;

/**
 * HQ5 (V5-4): production sozlamasida (YUZPLUS_API_DOCS berilmagan) API tavsifi va Swagger UI oʻchiq — barcha yoʻllar 404. Testlarning
 * umumiy application.properties yoqib qoʻyadi, shu yerda production holati qayta beriladi.
 */
@SpringBootTest(properties = {"springdoc.api-docs.enabled=false", "springdoc.swagger-ui.enabled=false"})
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class ApiDocsDisabledIT {

    @Autowired
    MockMvc mvc;

    @Test
    void docsAreNotFoundInProduction() throws Exception {
        for (String path : new String[] {"/api/openapi", "/api/openapi/swagger-config", "/v3/api-docs", "/v3/api-docs/swagger-config",
                "/api/docs", "/api/docs/index.html", "/swagger-ui/index.html"}) {
            int code = mvc.perform(get(path)).andReturn().getResponse().getStatus();
            assertThat(code).as(path).isIn(404);
        }
    }

    @Test
    void productionDefaultIsDisabled() throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/application.yml")) {
            assertThat(in).isNotNull();
            String yml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertThat(yml).contains("enabled: ${YUZPLUS_API_DOCS:false}").doesNotContain("YUZPLUS_API_DOCS:true");
        }
    }
}
