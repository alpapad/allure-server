package ru.iopump.qa.allure.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GoogleDomainOidcUserServiceTest {

    @Test
    @DisplayName("should accept a verified account of the allowed domain, whatever the case")
    void allowedDomain() {
        final OidcUser user = user(true, "Example.COM");

        assertThat(new GoogleDomainOidcUserService(request -> user, " example.com ").loadUser(null)).isSameAs(user);
    }

    @Test
    @DisplayName("should deny an account of another domain, and a personal account without hd")
    void otherDomain() {
        assertDenied(new GoogleDomainOidcUserService(request -> user(true, "other.com"), "example.com"));
        assertDenied(new GoogleDomainOidcUserService(request -> user(true, null), "example.com"));
    }

    @Test
    @DisplayName("should deny an account without a verified email, also with no allowed domain")
    void unverifiedEmail() {
        assertDenied(new GoogleDomainOidcUserService(request -> user(false, "example.com"), "example.com"));
        assertDenied(new GoogleDomainOidcUserService(request -> user(null, null), ""));
    }

    @Test
    @DisplayName("should accept any verified account when no domain is set")
    void noDomain() {
        final OidcUser user = user(true, null);

        assertThat(new GoogleDomainOidcUserService(request -> user, null).loadUser(null)).isSameAs(user);
    }

    private static void assertDenied(GoogleDomainOidcUserService service) {
        assertThatThrownBy(() -> service.loadUser(null))
            .isInstanceOf(OAuth2AuthenticationException.class)
            .satisfies(e -> assertThat(((OAuth2AuthenticationException) e).getError().getErrorCode())
                .isEqualTo(GoogleDomainOidcUserService.ACCESS_DENIED));
    }

    private static OidcUser user(Boolean emailVerified, String hd) {
        final Map<String, Object> claims = new HashMap<>();
        claims.put("sub", "1");
        claims.put("email", "a@example.com");
        if (emailVerified != null) {
            claims.put("email_verified", emailVerified);
        }
        if (hd != null) {
            claims.put("hd", hd);
        }
        final OidcIdToken token = new OidcIdToken("t", Instant.now(), Instant.now().plusSeconds(60), claims);
        return new DefaultOidcUser(List.of(), token);
    }
}
