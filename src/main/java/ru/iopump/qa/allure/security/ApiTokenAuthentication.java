package ru.iopump.qa.allure.security;

import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;

import java.io.Serial;
import java.util.Collection;

/**
 * The authentication that {@link ApiTokenAuthenticationFilter} makes for a valid {@code X-API-Token}.
 * It has its own class so that {@link RunApiGuardFilter} can tell a token login from a Basic or session login.
 */
public class ApiTokenAuthentication extends UsernamePasswordAuthenticationToken {

    @Serial
    private static final long serialVersionUID = 1L;

    /** Makes an authenticated token. */
    public ApiTokenAuthentication(Object principal, Object credentials,
                                  Collection<? extends GrantedAuthority> authorities) {
        super(principal, credentials, authorities);
    }
}
