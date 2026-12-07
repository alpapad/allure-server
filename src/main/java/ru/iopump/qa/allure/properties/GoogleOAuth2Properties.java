package ru.iopump.qa.allure.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Google OAuth2 client settings ({@code app.security.oauth2.google}). The defaults in application.yaml read
 * {@code OAUTH2_GOOGLE_ALLURE_CLIENT_ID}, {@code OAUTH2_GOOGLE_ALLURE_CLIENT_SECRET} and
 * {@code OAUTH2_GOOGLE_ALLOWED_DOMAIN}. They are used only when {@code app.security.enable-oauth2} is true; see
 * {@link ru.iopump.qa.allure.security.OAuth2LoginConfiguration}.
 *
 * @param allowedDomain Google Workspace domain (the {@code hd} claim) that may sign in, for example
 *                      {@code example.com}. Empty: every Google account with a verified email may sign in.
 */
@ConfigurationProperties(prefix = "app.security.oauth2.google")
public record GoogleOAuth2Properties(String clientId, String clientSecret, String allowedDomain) {

    @Override
    public String toString() {
        // Never print the credentials.
        return "GoogleOAuth2Properties[clientId=" + (isBlank(clientId) ? "<empty>" : "<set>")
            + ", clientSecret=" + (isBlank(clientSecret) ? "<empty>" : "<set>")
            + ", allowedDomain=" + (isBlank(allowedDomain) ? "<any>" : allowedDomain) + "]";
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
