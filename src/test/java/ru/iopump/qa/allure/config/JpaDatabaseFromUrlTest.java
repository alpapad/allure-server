package ru.iopump.qa.allure.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;

class JpaDatabaseFromUrlTest {

    private static String resolve(String url, String explicit) {
        final MockEnvironment env = new MockEnvironment();
        if (url != null) {
            env.setProperty("spring.datasource.url", url);
        }
        if (explicit != null) {
            env.setProperty("spring.jpa.database", explicit);
        }
        new JpaDatabaseFromUrl().postProcessEnvironment(env, null);
        return env.getProperty("spring.jpa.database");
    }

    @Test
    void postgresUrlGivesPostgresql() {
        assertThat(resolve("jdbc:postgresql://db:5432/allure", null)).isEqualTo("postgresql");
    }

    @Test
    void h2UrlGivesH2() {
        assertThat(resolve("jdbc:h2:file:./allure/db;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE", null)).isEqualTo("h2");
    }

    @Test
    void explicitValueWins() {
        assertThat(resolve("jdbc:postgresql://db:5432/allure", "h2")).isEqualTo("h2");
    }

    @Test
    void unknownOrMissingUrlSetsNothing() {
        assertThat(resolve("jdbc:mysql://db/allure", null)).isNull();
        assertThat(resolve(null, null)).isNull();
    }
}
