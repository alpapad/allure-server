package ru.iopump.qa.allure.security;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.oauth2.client.CommonOAuth2Provider;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import ru.iopump.qa.allure.properties.AppSecurityProperties;
import ru.iopump.qa.allure.properties.GoogleOAuth2Properties;

import java.util.Collections;
import java.util.Iterator;

/**
 * The OAuth2 client registration for the Google login.
 * <p>
 * The bean is unconditional on purpose. Spring AOT (the native image) fixes the bean definitions and every
 * {@code @Profile} or {@code @Conditional*} at build time, so Spring Boot's own registration (gated on the
 * {@code spring.security.oauth2.client.registration.*} properties at build time) would never exist in the
 * image. This method runs at start time, so {@code app.security.enable-oauth2} and the credentials come from
 * the environment of the running server, in the JVM image and in the native image.
 * <p>
 * {@link CommonOAuth2Provider#GOOGLE} gives fixed Google endpoints, so the start makes no OpenID discovery call.
 */
@Configuration(proxyBeanMethods = false)
@Slf4j
public class OAuth2LoginConfiguration {

    static final String REGISTRATION_ID = "google";

    @Bean
    public ClientRegistrationRepository clientRegistrationRepository(AppSecurityProperties security,
                                                                     GoogleOAuth2Properties google) {
        if (!security.enableOauth2()) {
            return new NoClientRegistrations();
        }
        if (isBlank(google.clientId()) || isBlank(google.clientSecret())) {
            throw new IllegalStateException("[ALLURE SERVER SECURITY] OAuth2 login is enabled "
                + "(app.security.enable-oauth2=true), but the Google client id or secret is empty. "
                + "Set OAUTH2_GOOGLE_ALLURE_CLIENT_ID and OAUTH2_GOOGLE_ALLURE_CLIENT_SECRET.");
        }
        log.info("[ALLURE SERVER SECURITY] OAuth2 login with Google is enabled");
        // InMemoryClientRegistrationRepository is Iterable: the login page uses that to show the Google link.
        return new InMemoryClientRegistrationRepository(CommonOAuth2Provider.GOOGLE.getBuilder(REGISTRATION_ID)
            .clientId(google.clientId())
            .clientSecret(google.clientSecret())
            .build());
    }

    /**
     * Unconditional for the same reason as the repository: the bean definition is fixed at build time, the
     * allowed domain is read at start time. It is used only when OAuth2 login is on.
     */
    @Bean
    public OAuth2UserService<OidcUserRequest, OidcUser> oidcUserService(GoogleOAuth2Properties google) {
        if (!isBlank(google.allowedDomain())) {
            log.info("[ALLURE SERVER SECURITY] OAuth2 login is limited to the Google domain '{}'",
                google.allowedDomain().trim());
        }
        return new GoogleDomainOidcUserService(google.allowedDomain());
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    /** OAuth2 login is off: no registrations. (InMemoryClientRegistrationRepository refuses an empty list.) */
    static final class NoClientRegistrations implements ClientRegistrationRepository, Iterable<ClientRegistration> {

        @Override
        public ClientRegistration findByRegistrationId(String registrationId) {
            return null;
        }

        @Override
        public Iterator<ClientRegistration> iterator() {
            return Collections.emptyIterator();
        }
    }
}
