package ru.iopump.qa.allure.config;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.util.Locale;
import java.util.Map;

/**
 * Sets {@code spring.jpa.database} from the JDBC URL when no property source sets it.
 * <p>
 * A deployment then needs only {@code SPRING_DATASOURCE_URL}, {@code SPRING_DATASOURCE_USERNAME} and
 * {@code SPRING_DATASOURCE_PASSWORD} to change the database. {@code jdbc:postgresql:} gives {@code postgresql},
 * {@code jdbc:h2:} gives {@code h2}. Another URL gives no value, and Hibernate finds the dialect itself.
 * An explicit {@code spring.jpa.database} (for example {@code SPRING_JPA_DATABASE}) always wins: the value of
 * this class is in the last property source.
 * <p>
 * The class is registered in {@code META-INF/spring.factories}. It is not a bean.
 */
public class JpaDatabaseFromUrl implements EnvironmentPostProcessor {

    static final String URL_PROPERTY = "spring.datasource.url";
    static final String DATABASE_PROPERTY = "spring.jpa.database";
    static final String SOURCE_NAME = "jpaDatabaseFromUrl";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (environment.containsProperty(DATABASE_PROPERTY)) {
            return;
        }
        final String database = databaseOf(environment.getProperty(URL_PROPERTY));
        if (database != null) {
            environment.getPropertySources().addLast(new MapPropertySource(SOURCE_NAME,
                Map.of(DATABASE_PROPERTY, database)));
        }
    }

    /** The {@code spring.jpa.database} value for a JDBC URL, or null when the URL is unknown or not set. */
    static String databaseOf(String url) {
        if (url == null) {
            return null;
        }
        final String lower = url.trim().toLowerCase(Locale.ROOT);
        if (lower.startsWith("jdbc:postgresql:")) {
            return "postgresql";
        }
        if (lower.startsWith("jdbc:h2:")) {
            return "h2";
        }
        return null;
    }
}
