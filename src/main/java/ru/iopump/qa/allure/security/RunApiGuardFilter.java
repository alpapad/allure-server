package ru.iopump.qa.allure.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * First layer of the rule "only an API token opens the run API" (Q3). It guards {@code /api/run} and
 * {@code /api/run/**}. A request passes only when the authentication is an {@link ApiTokenAuthentication}
 * with the role USER or ADMIN. A session login, a Basic login, a guest and an anonymous caller get 401 with
 * {@code WWW-Authenticate: X-API-Token realm="api"}, whatever {@code requireApiAuth} says.
 * <p>
 * The filter runs after {@link ApiTokenAuthenticationFilter} and before the Basic filter. It is created with
 * {@code new} in the security chain and is NOT a Spring bean: a bean would also be registered as a servlet
 * filter outside the chain.
 */
@Slf4j
public class RunApiGuardFilter extends OncePerRequestFilter {

    private static final String BASE = "/api/run";
    private static final String ROLE_USER = "ROLE_USER";
    private static final String ROLE_ADMIN = "ROLE_ADMIN";

    @Override
    protected boolean shouldNotFilter(@NonNull HttpServletRequest request) {
        final String path = pathOf(request);
        return !(path.equals(BASE) || path.startsWith(BASE + "/"));
    }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain filterChain) throws ServletException, IOException {
        final Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        final String reason = refusalReason(authentication);
        if (reason == null) {
            filterChain.doFilter(request, response);
            return;
        }
        log.debug("Run API call {} {} refused: {}", request.getMethod(), pathOf(request), reason);
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, ApiTokenAuthenticationFilter.WWW_AUTHENTICATE_VALUE);
        response.sendError(HttpServletResponse.SC_UNAUTHORIZED, "API token required");
    }

    private static String refusalReason(Authentication authentication) {
        if (authentication == null) {
            return "no authentication";
        }
        if (!(authentication instanceof ApiTokenAuthentication)) {
            return "not a token authentication";
        }
        if (!authentication.isAuthenticated()) {
            return "token authentication is not authenticated";
        }
        final boolean allowed = authentication.getAuthorities().stream()
            .anyMatch(a -> ROLE_USER.equals(a.getAuthority()) || ROLE_ADMIN.equals(a.getAuthority()));
        return allowed ? null : "token role is not USER or ADMIN";
    }

    /** Servlet path and path info: no context path, no path parameters. */
    private static String pathOf(HttpServletRequest request) {
        final String servletPath = request.getServletPath() == null ? "" : request.getServletPath();
        final String pathInfo = request.getPathInfo() == null ? "" : request.getPathInfo();
        return servletPath + pathInfo;
    }
}
