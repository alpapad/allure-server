package ru.iopump.qa.allure.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Google OAuth2 client credentials ({@code app.security.oauth2.google}). The defaults in application.yaml read
 * {@code OAUTH2_GOOGLE_ALLURE_CLIENT_ID} and {@code OAUTH2_GOOGLE_ALLURE_CLIENT_SECRET}. They are used only when
 * {@code app.security.enable-oauth2} is true; see {@link ru.iopump.qa.allure.security.OAuth2LoginConfiguration}.
 */
@ConfigurationProperties(prefix = "app.security.oauth2.google")
public record GoogleOAuth2Properties(String clientId, String clientSecret) {

    @Override
    public String toString() {
        // Never print the credentials.
        return "GoogleOAuth2Properties[clientId=" + (isBlank(clientId) ? "<empty>" : "<set>")
            + ", clientSecret=" + (isBlank(clientSecret) ? "<empty>" : "<set>") + "]";
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
