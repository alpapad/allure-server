package ru.iopump.qa.allure.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * OAuth2 login switched on with properties only (no Spring profile), as the native image needs.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:oauth2-login-test-db;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
    "spring.flyway.enabled=false",
    "spring.jpa.hibernate.ddl-auto=create-drop",
    "app.security.enable-oauth2=true",
    "app.security.oauth2.google.client-id=test-client-id",
    "app.security.oauth2.google.client-secret=test-client-secret",
    "basic.auth.enable=false",
    "gg.jte.development-mode=false",
    "gg.jte.use-precompiled-templates=true"
})
class OAuth2LoginIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    @DisplayName("should redirect the Google login to accounts.google.com with the client id and the redirect URI")
    void googleAuthorizationRedirect() throws Exception {
        final String location = mockMvc.perform(get("/oauth2/authorization/google"))
            .andExpect(status().is3xxRedirection())
            .andReturn().getResponse().getHeader("Location");

        assertThat(location)
            .startsWith("https://accounts.google.com/")
            .contains("client_id=test-client-id")
            .contains("redirect_uri=http://localhost/login/oauth2/code/google");
    }

    @Test
    @DisplayName("should show the Google link on the login page")
    void loginPageLink() throws Exception {
        final String page = mockMvc.perform(get("/login"))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();

        assertThat(page).contains("/oauth2/authorization/google");
    }

    @Test
    @DisplayName("should keep the API closed to anonymous callers on the first start with OAuth2 login")
    void apiClosedByDefault() throws Exception {
        mockMvc.perform(get("/api/report"))
            .andExpect(status().isUnauthorized());
    }
}
