package ru.iopump.qa.allure.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import ru.iopump.qa.allure.properties.AppSecurityProperties;
import ru.iopump.qa.allure.properties.GoogleOAuth2Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OAuth2LoginConfigurationTest {

    private final OAuth2LoginConfiguration configuration = new OAuth2LoginConfiguration();

    @Test
    @DisplayName("should give an empty repository when OAuth2 login is off, also without credentials")
    void disabled() {
        final ClientRegistrationRepository repository = configuration.clientRegistrationRepository(
            new AppSecurityProperties(null, false, null), new GoogleOAuth2Properties("", "", null));

        assertThat(repository.findByRegistrationId("google")).isNull();
        assertThat((Iterable<?>) repository).isEmpty();
    }

    @Test
    @DisplayName("should give the Google registration with the credentials when OAuth2 login is on")
    void enabled() {
        final ClientRegistrationRepository repository = configuration.clientRegistrationRepository(
            new AppSecurityProperties(null, true, null), new GoogleOAuth2Properties("id-1", "secret-1", null));

        final ClientRegistration google = repository.findByRegistrationId("google");
        assertThat(google.getClientId()).isEqualTo("id-1");
        assertThat(google.getClientSecret()).isEqualTo("secret-1");
        assertThat(google.getProviderDetails().getAuthorizationUri()).startsWith("https://accounts.google.com/");
        assertThat(google.getScopes()).contains("openid", "profile", "email");
        assertThat(google.getRedirectUri()).isEqualTo("{baseUrl}/{action}/oauth2/code/{registrationId}");
        assertThat((Iterable<?>) repository).hasSize(1);
    }

    @Test
    @DisplayName("should stop the start without printing the values when OAuth2 login is on and a credential is empty")
    void enabledWithoutCredentials() {
        final AppSecurityProperties on = new AppSecurityProperties(null, true, null);

        assertThatThrownBy(() -> configuration.clientRegistrationRepository(on, new GoogleOAuth2Properties("id-1", " ", null)))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("OAUTH2_GOOGLE_ALLURE_CLIENT_SECRET")
            .hasMessageNotContaining("id-1");
        assertThatThrownBy(() -> configuration.clientRegistrationRepository(on, new GoogleOAuth2Properties(null, "s", null)))
            .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("should seed require-api-auth from enable-oauth2 when it is not set, and keep an explicit value")
    void requireApiAuthDefault() {
        assertThat(new AppSecurityProperties(null, true, null).requireApiAuth()).isTrue();
        assertThat(new AppSecurityProperties(null, false, null).requireApiAuth()).isFalse();
        assertThat(new AppSecurityProperties(false, true, null).requireApiAuth()).isFalse();
    }

    @Test
    @DisplayName("should require a login by default when OAuth2 login is on, and keep an explicit value")
    void requireLoginDefault() {
        assertThat(new AppSecurityProperties(null, true, null).requireLogin()).isTrue();
        assertThat(new AppSecurityProperties(null, false, null).requireLogin()).isFalse();
        assertThat(new AppSecurityProperties(null, true, false).requireLogin()).isFalse();
        assertThat(new AppSecurityProperties(null, false, true).requireLogin()).isTrue();
    }

    @Test
    @DisplayName("should not print the credentials in toString")
    void noSecretInToString() {
        assertThat(new GoogleOAuth2Properties("id-1", "secret-1", null).toString())
            .doesNotContain("id-1").doesNotContain("secret-1");
    }
}
