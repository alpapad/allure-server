package ru.iopump.qa.allure.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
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
    "app.security.oauth2.google.allowed-domain=example.com",
    "basic.auth.enable=false",
    // Not the default admin/admin, so the first login is not forced to change the password.
    "basic.auth.password=" + OAuth2LoginIntegrationTest.ADMIN_PASSWORD,
    "gg.jte.development-mode=false",
    "gg.jte.use-precompiled-templates=true"
})
class OAuth2LoginIntegrationTest {

    static final String ADMIN_PASSWORD = "Oauth2-Test-Admin-1";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private OAuth2UserService<OidcUserRequest, OidcUser> oidcUserService;

    @LocalServerPort
    private int serverPort;

    @LocalManagementPort
    private int managementPort;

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
    @DisplayName("should give oauth2Login the user service that checks the allowed domain")
    void domainCheckingUserService() {
        assertThat(oidcUserService).isInstanceOf(GoogleDomainOidcUserService.class);
    }

    @Test
    @DisplayName("should show the Google link on the login page")
    void loginPageLink() throws Exception {
        final String page = mockMvc.perform(get("/login"))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();

        assertThat(page).contains("/oauth2/authorization/google");
        assertThat(page).contains("name=\"username\"").contains("name=\"password\"");
    }

    @Test
    @DisplayName("should sign in a local account with the login form, and refuse a wrong password")
    void formLogin() throws Exception {
        mockMvc.perform(post("/login").with(csrf()).param("username", "admin").param("password", ADMIN_PASSWORD))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/"));
        mockMvc.perform(post("/login").with(csrf()).param("username", "admin").param("password", "wrong"))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/login?error"));
    }

    @Test
    @DisplayName("should send an anonymous browser on a UI page to the login page (require-login follows OAuth2)")
    void uiPagesNeedLogin() throws Exception {
        for (String page : new String[] {"/app/reports", "/app/results", "/app/about", "/"}) {
            final String location = mockMvc.perform(get(page).accept(MediaType.TEXT_HTML))
                .andExpect(status().is3xxRedirection())
                .andReturn().getResponse().getHeader("Location");
            assertThat(location).as(page).endsWith("/login");
        }
    }

    @Test
    @DisplayName("should keep the static assets and the login page public")
    void publicPaths() throws Exception {
        mockMvc.perform(get("/favicon.ico")).andExpect(status().isOk());
        mockMvc.perform(get("/login")).andExpect(status().isOk());
    }

    @Test
    @DisplayName("should serve the public health check on the management port only")
    void healthOnManagementPort() throws Exception {
        final HttpClient client = HttpClient.newHttpClient();
        final HttpResponse<String> management = client.send(HttpRequest.newBuilder(
            URI.create("http://localhost:" + managementPort + "/actuator/health")).build(), BodyHandlers.ofString());
        final HttpResponse<String> main = client.send(HttpRequest.newBuilder(
            URI.create("http://localhost:" + serverPort + "/actuator/health")).build(), BodyHandlers.ofString());

        assertThat(managementPort).isNotEqualTo(serverPort);
        assertThat(management.statusCode()).isEqualTo(200);
        assertThat(management.body()).contains("UP");
        assertThat(main.statusCode()).isNotEqualTo(200);
    }

    @Test
    @DisplayName("should open the UI for a signed-in user")
    void signedInUser() throws Exception {
        mockMvc.perform(get("/app/reports").with(httpBasic("admin", ADMIN_PASSWORD)))
            .andExpect(status().isOk());
    }

    @Test
    @DisplayName("should keep the API closed to anonymous callers on the first start with OAuth2 login")
    void apiClosedByDefault() throws Exception {
        mockMvc.perform(get("/api/report"))
            .andExpect(status().isUnauthorized());
    }
}
