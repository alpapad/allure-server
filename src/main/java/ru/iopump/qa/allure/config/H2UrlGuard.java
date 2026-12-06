package ru.iopump.qa.allure.config;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.ConfigurableEnvironment;

import java.util.Locale;

/**
 * Stops the start when the H2 URL lacks the flags that the Flyway migrations need.
 * <p>
 * The migrations are PostgreSQL SQL. H2 runs them with {@code MODE=PostgreSQL}. {@code DATABASE_TO_LOWER=TRUE}
 * makes unquoted names lower case, as in PostgreSQL. The check runs before any bean exists, so before Flyway
 * and Hibernate. It does not change the URL. It does nothing when {@code spring.datasource.url} is not set
 * or is not an H2 URL.
 * <p>
 * The class is registered in {@code META-INF/spring.factories}. It is not a bean.
 */
public class H2UrlGuard implements EnvironmentPostProcessor {

    static final String URL_PROPERTY = "spring.datasource.url";
    static final String H2_PREFIX = "jdbc:h2:";
    static final String MODE_FLAG = "MODE=POSTGRESQL";
    static final String LOWER_FLAG = "DATABASE_TO_LOWER=TRUE";
    static final String RECOMMENDED_URL =
        "jdbc:h2:file:./allure/db;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        String url = environment.getProperty(URL_PROPERTY);
        if (url == null || !url.toLowerCase(Locale.ROOT).startsWith(H2_PREFIX)) {
            return;
        }
        String upper = url.toUpperCase(Locale.ROOT);
        if (upper.contains(MODE_FLAG) && upper.contains(LOWER_FLAG)) {
            return;
        }
        throw new IllegalStateException(
            "The H2 URL '" + safeUrl(url) + "' (property " + URL_PROPERTY + ") needs the flags MODE=PostgreSQL"
                + " and DATABASE_TO_LOWER=TRUE. The database migrations are PostgreSQL SQL."
                + " Recommended URL: " + RECOMMENDED_URL + ". The server does not change the URL."
                + " Do not change DATABASE_TO_LOWER on an existing database."
        );
    }

    /** Returns only the part of the URL before the first ';' or '?', so that a password in the URL is not shown. */
    private static String safeUrl(String url) {
        int end = url.length();
        for (char separator : new char[] {';', '?'}) {
            int index = url.indexOf(separator);
            if (index >= 0 && index < end) {
                end = index;
            }
        }
        return url.substring(0, end);
    }
}
