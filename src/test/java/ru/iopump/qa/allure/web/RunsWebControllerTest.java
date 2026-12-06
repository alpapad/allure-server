package ru.iopump.qa.allure.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import ru.iopump.qa.allure.controller.RunApiTestSupport;
import ru.iopump.qa.allure.entity.RunStatus;
import ru.iopump.qa.allure.model.RunOpenRequest;
import ru.iopump.qa.allure.service.RunService;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The runs page is open to read. The Abort and Complete posts need a signed-in user who is not a guest, and CSRF. */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:runs-web-test;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
    "spring.flyway.enabled=true",
    "spring.jpa.hibernate.ddl-auto=validate",
    "app.security.require-api-auth=false",
    "basic.auth.enable=false",
    "gg.jte.development-mode=false",
    "gg.jte.use-precompiled-templates=true"
})
class RunsWebControllerTest extends RunApiTestSupport {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private RunService runService;

    private UUID openRun() {
        final RunOpenRequest request = new RunOpenRequest();
        request.setPath(List.of("runs-web", UUID.randomUUID().toString().substring(0, 8)));
        request.setExternalId(UUID.randomUUID().toString());
        return runService.openOrJoin(request, "ci", "http://host/").run().getId();
    }

    @Test
    @DisplayName("should show the runs page to everyone and let only a signed-in non-guest user abort or complete a run")
    void pageAndButtons() throws Exception {
        final UUID id = openRun();

        mockMvc.perform(get("/app/runs")).andExpect(status().isOk());
        mockMvc.perform(get("/app/runs/grid")).andExpect(status().isOk());

        for (String action : new String[]{"abort", "complete"}) {
            final String url = "/app/runs/{id}/" + action;
            // anonymous: 401; guest: 403; no CSRF: 403
            mockMvc.perform(post(url, id).with(csrf())).andExpect(status().isUnauthorized());
            mockMvc.perform(post(url, id).with(csrf()).with(user("guest").roles("GUEST")))
                .andExpect(status().isForbidden());
            mockMvc.perform(post(url, id).with(user("someone").roles("USER"))).andExpect(status().isForbidden());
        }
        assertThat(runService.get(id).getStatus()).isEqualTo(RunStatus.OPEN);

        mockMvc.perform(post("/app/runs/{id}/abort", id).with(csrf()).with(user("someone").roles("USER")))
            .andExpect(status().isOk());
        assertThat(runService.get(id).getStatus()).isEqualTo(RunStatus.ABORTED);
    }
}
