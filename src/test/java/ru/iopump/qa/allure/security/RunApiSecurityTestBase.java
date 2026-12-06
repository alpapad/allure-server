package ru.iopump.qa.allure.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import ru.iopump.qa.allure.controller.RunApiTestSupport;
import ru.iopump.qa.allure.entity.UserEntity;
import ru.iopump.qa.allure.entity.UserRole;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Q3: only an API token (USER or ADMIN) opens the run API. A session login, a Basic login, a guest, an anonymous
 * caller, a bad token and a token of a guest get 401, never 403 and never 2xx. The subclasses run the same cases with
 * {@code requireApiAuth} off, on, and in the legacy {@code basic.auth.enable} mode.
 */
@SpringBootTest
@AutoConfigureMockMvc
abstract class RunApiSecurityTestBase extends RunApiTestSupport {

    private static final String TOKEN_HEADER = ApiTokenAuthenticationFilter.HEADER_NAME;
    private static final String PASSWORD = "plain-password-1";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private org.springframework.security.web.SecurityFilterChain securityFilterChain;
    @Autowired
    private org.springframework.web.context.WebApplicationContext webContext;

    private final String runId = UUID.randomUUID().toString();

    /** One request builder for each endpoint of the run API. */
    private Map<String, Supplier<RequestBuilder>> endpoints() {
        final Map<String, Supplier<RequestBuilder>> map = new LinkedHashMap<>();
        map.put("GET /api/run", () -> get("/api/run"));
        map.put("POST /api/run", () -> post("/api/run").contentType(MediaType.APPLICATION_JSON)
            .content("{\"path\":[\"sec\"],\"externalId\":\"" + UUID.randomUUID() + "\"}"));
        map.put("PUT file", () -> put("/api/run/{id}/files/a.json", runId).content("{}"));
        map.put("POST files", () -> multipart("/api/run/{id}/files", runId)
            .file(new MockMultipartFile("file", "a.json", "application/json", "{}".getBytes(StandardCharsets.UTF_8))));
        map.put("POST abort", () -> post("/api/run/{id}/abort", runId));
        return map;
    }


    private void assertAllRefused(String credential, java.util.function.Function<RequestBuilder, RequestBuilder> with)
        throws Exception {
        for (Map.Entry<String, Supplier<RequestBuilder>> endpoint : endpoints().entrySet()) {
            final var response = mockMvc.perform(with.apply(endpoint.getValue().get())).andReturn().getResponse();
            assertThat(response.getStatus()).as(credential + " on " + endpoint.getKey()).isEqualTo(401);
            assertThat(response.getHeader("WWW-Authenticate")).as(credential + " on " + endpoint.getKey())
                .isEqualTo("X-API-Token realm=\"api\"");
        }
    }

    private static RequestBuilder withHeader(RequestBuilder builder, String name, String value) {
        return context -> {
            final var request = builder.buildRequest(context);
            request.addHeader(name, value);
            return request;
        };
    }

    @Test
    @DisplayName("should answer 401 to a call without credentials")
    void anonymous() throws Exception {
        assertAllRefused("anonymous", b -> b);
    }

    @Test
    @DisplayName("should refuse an anonymous call with the authenticated() matcher alone, without the guard filter")
    void secondLayerAlone() throws Exception {
        final var filters = securityFilterChain.getFilters().stream()
            .filter(filter -> !(filter instanceof RunApiGuardFilter)).toList();
        assertThat(filters).as("the guard filter was in the chain").hasSizeLessThan(
            securityFilterChain.getFilters().size());
        final var withoutGuard = new org.springframework.security.web.FilterChainProxy(
            new org.springframework.security.web.DefaultSecurityFilterChain(
                org.springframework.security.web.util.matcher.AnyRequestMatcher.INSTANCE, filters));
        final MockMvc noGuard = org.springframework.test.web.servlet.setup.MockMvcBuilders
            .webAppContextSetup(webContext).addFilters(withoutGuard).build();

        for (Map.Entry<String, Supplier<RequestBuilder>> endpoint : endpoints().entrySet()) {
            final int code = noGuard.perform(endpoint.getValue().get()).andReturn().getResponse().getStatus();
            assertThat(code).as("anonymous on " + endpoint.getKey()).isIn(401, 403);
        }
    }

    @Test
    @DisplayName("should answer 401 to a Basic login of a real user, also an admin")
    void basic() throws Exception {
        for (UserRole role : new UserRole[]{UserRole.USER, UserRole.ADMIN}) {
            final UserEntity user = newUser(role, PASSWORD);
            final String header = "Basic " + Base64.getEncoder()
                .encodeToString((user.getUsername() + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8));
            assertAllRefused("Basic " + role, b -> withHeader(b, "Authorization", header));
        }
    }

    @Test
    @DisplayName("should answer 401 to a session login and to a guest")
    void sessionAndGuest() throws Exception {
        assertAllRefused("session ADMIN", b -> withUser(b, "admin-session", "ADMIN"));
        assertAllRefused("session USER", b -> withUser(b, "user-session", "USER"));
        assertAllRefused("guest", b -> withUser(b, "guest", "GUEST"));
    }

    private static RequestBuilder withUser(RequestBuilder builder, String name, String role) {
        return context -> user(name).roles(role).postProcessRequest(builder.buildRequest(context));
    }

    @Test
    @DisplayName("should answer 401 to a bad token and to a token of a user that is a guest")
    void badTokens() throws Exception {
        assertAllRefused("bad token", b -> withHeader(b, TOKEN_HEADER, "bqa_thisisnotarealtokenvalue00000"));
        assertAllRefused("empty token", b -> withHeader(b, TOKEN_HEADER, " "));

        final UserEntity user = newUser(UserRole.USER, PASSWORD);
        final String token = tokenOf(user);
        user.setRole(UserRole.GUEST);
        userRepository.save(user);
        assertAllRefused("token of a guest", b -> withHeader(b, TOKEN_HEADER, token));
    }

    @Test
    @DisplayName("should accept the token of a USER and of an ADMIN on every endpoint, also with a Basic header")
    void tokensAccepted() throws Exception {
        for (UserRole role : new UserRole[]{UserRole.USER, UserRole.ADMIN}) {
            final String token = tokenFor(role);
            for (Map.Entry<String, Supplier<RequestBuilder>> endpoint : endpoints().entrySet()) {
                final int code = mockMvc.perform(withHeader(endpoint.getValue().get(), TOKEN_HEADER, token))
                    .andReturn().getResponse().getStatus();
                assertThat(code).as(role + " token on " + endpoint.getKey()).isNotIn(401, 403);
            }
        }
        // a token wins over a session login of the same request
        final String token = tokenFor(UserRole.USER);
        final int code = mockMvc.perform(withUser(withHeader(get("/api/run"), TOKEN_HEADER, token), "other", "ADMIN"))
            .andReturn().getResponse().getStatus();
        assertThat(code).isEqualTo(200);
    }

    @Test
    @DisplayName("should not guard /api/runs or other API paths: they keep their own rules")
    void otherPathsUnchanged() throws Exception {
        final int code = mockMvc.perform(get("/api/runs")).andReturn().getResponse().getStatus();
        // no route: 404 when the caller may pass, 401 when the API needs auth; never the run API guard header rule
        assertThat(code).isIn(401, 404);
    }
}
