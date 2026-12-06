package ru.iopump.qa.allure.controller;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import ru.iopump.qa.allure.service.LiveViewerRegistry;
import ru.iopump.qa.allure.service.SystemSettingsService;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** {@code /allure/runs/**} has the same gate as {@code /allure/reports/**}: no new matcher. */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:live-security-test;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
    "spring.flyway.enabled=true",
    "spring.jpa.hibernate.ddl-auto=validate",
    "app.security.require-api-auth=false",
    "basic.auth.enable=false",
    "gg.jte.development-mode=false",
    "gg.jte.use-precompiled-templates=true"
})
class LiveRunSecurityTest extends RunApiTestSupport {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private SystemSettingsService settings;
    @Autowired
    private LiveViewerRegistry viewers;

    @AfterEach
    void restore() {
        settings.updateRequireApiAuth(false, "test-actor");
    }

    @Test
    @DisplayName("should refuse an anonymous caller with 401 when requireApiAuth is true, for every live URL")
    void anonymousRefused() throws Exception {
        settings.updateRequireApiAuth(true, "test-actor");
        final UUID id = UUID.randomUUID();

        for (String url : new String[]{"/allure/runs/" + id + "/", "/allure/runs/" + id + "/version.json",
            "/allure/runs/" + id + "/v1/index.html"}) {
            mockMvc.perform(get(url)).andExpect(status().isUnauthorized());
        }
        assertThat(viewers.lastLook(id)).as("no signal for a refused call").isEmpty();
    }

    @Test
    @DisplayName("should let the guest fallback reach the controller when requireApiAuth is false, and answer 404 for an unknown run")
    void guestAllowed() throws Exception {
        final UUID id = UUID.randomUUID();

        mockMvc.perform(get("/allure/runs/{id}/", id)).andExpect(status().isNotFound());
        mockMvc.perform(get("/allure/runs/{id}/version.json", id)).andExpect(status().isNotFound());
        assertThat(viewers.lastLook(id)).isEmpty();
    }
}
