package ru.iopump.qa.allure.security;

import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;

import java.util.Locale;

/**
 * Loads the Google user and accepts only a verified email of the allowed Workspace domain (the {@code hd}
 * claim of the ID token). With no allowed domain, every verified email is accepted. Spring Security's
 * {@code oauth2Login()} finds this bean by its type.
 */
public class GoogleDomainOidcUserService implements OAuth2UserService<OidcUserRequest, OidcUser> {

    static final String ACCESS_DENIED = "access_denied";

    private final OAuth2UserService<OidcUserRequest, OidcUser> delegate;
    private final String allowedDomain;

    public GoogleDomainOidcUserService(String allowedDomain) {
        this(new OidcUserService(), allowedDomain);
    }

    GoogleDomainOidcUserService(OAuth2UserService<OidcUserRequest, OidcUser> delegate, String allowedDomain) {
        this.delegate = delegate;
        this.allowedDomain = allowedDomain == null || allowedDomain.isBlank()
            ? null
            : allowedDomain.trim().toLowerCase(Locale.ROOT);
    }

    @Override
    public OidcUser loadUser(OidcUserRequest userRequest) {
        final OidcUser user = delegate.loadUser(userRequest);
        if (!Boolean.TRUE.equals(user.getEmailVerified())) {
            throw denied("The Google account has no verified email.");
        }
        if (allowedDomain != null) {
            final Object hd = user.getClaims().get("hd");
            if (!(hd instanceof String domain) || !allowedDomain.equals(domain.toLowerCase(Locale.ROOT))) {
                throw denied("Only accounts of " + allowedDomain + " can sign in.");
            }
        }
        return user;
    }

    private static OAuth2AuthenticationException denied(String description) {
        return new OAuth2AuthenticationException(new OAuth2Error(ACCESS_DENIED, description, null), description);
    }
}
