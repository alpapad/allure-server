package ru.iopump.qa.allure.security;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class RunApiGuardFilterTest {

    private final RunApiGuardFilter filter = new RunApiGuardFilter();
    private final FilterChain chain = mock(FilterChain.class);

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private static MockHttpServletRequest request(String uri) {
        final MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
        request.setServletPath(uri);
        return request;
    }

    private MockHttpServletResponse run(String uri) throws Exception {
        final MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request(uri), response, chain);
        return response;
    }

    private static void login(org.springframework.security.core.Authentication authentication) {
        SecurityContextHolder.getContext().setAuthentication(authentication);
    }

    @Test
    @DisplayName("should guard /api/run and /api/run/** only, not /api/runs or /api/running")
    void guardedPaths() {
        assertThat(filter.shouldNotFilter(request("/api/run"))).isFalse();
        assertThat(filter.shouldNotFilter(request("/api/run/x"))).isFalse();
        assertThat(filter.shouldNotFilter(request("/api/run/x/files/a.json"))).isFalse();
        assertThat(filter.shouldNotFilter(request("/api/runs"))).isTrue();
        assertThat(filter.shouldNotFilter(request("/api/running"))).isTrue();
        assertThat(filter.shouldNotFilter(request("/api/report"))).isTrue();
        assertThat(filter.shouldNotFilter(request("/api/result/run"))).isTrue();
    }

    @Test
    @DisplayName("should pass a token authentication of a USER and of an ADMIN")
    void tokenPasses() throws Exception {
        for (String role : List.of("ROLE_USER", "ROLE_ADMIN")) {
            login(new ApiTokenAuthentication("u", "N/A", List.of(new SimpleGrantedAuthority(role))));
            final MockHttpServletResponse response = run("/api/run/x");

            assertThat(response.getStatus()).as(role).isEqualTo(200);
        }
        verify(chain, org.mockito.Mockito.times(2)).doFilter(org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any());
    }

    @Test
    @DisplayName("should answer 401 with WWW-Authenticate to a login that is not a token (Basic or session)")
    void basicRefused() throws Exception {
        login(new UsernamePasswordAuthenticationToken("u", "p", List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));

        final MockHttpServletResponse response = run("/api/run");

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getHeader("WWW-Authenticate")).isEqualTo("X-API-Token realm=\"api\"");
        verify(chain, never()).doFilter(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    @DisplayName("should answer 401 to a token of a GUEST, to an anonymous caller and to no authentication")
    void otherRefused() throws Exception {
        login(new ApiTokenAuthentication("g", "N/A", List.of(new SimpleGrantedAuthority("ROLE_GUEST"))));
        assertThat(run("/api/run/x").getStatus()).isEqualTo(401);

        login(new AnonymousAuthenticationToken("k", "anonymousUser", AuthorityUtils.createAuthorityList("ROLE_GUEST")));
        assertThat(run("/api/run/x").getStatus()).isEqualTo(401);

        SecurityContextHolder.clearContext();
        assertThat(run("/api/run/x").getStatus()).isEqualTo(401);
        verify(chain, never()).doFilter(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    @DisplayName("should not touch a request outside the run API")
    void otherPathUntouched() throws Exception {
        final MockHttpServletResponse response = run("/api/report");

        assertThat(response.getStatus()).isEqualTo(200);
        verify(chain).doFilter(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }
}
