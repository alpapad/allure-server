package ru.iopump.qa.allure.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class H2UrlGuardTest {

    private final H2UrlGuard guard = new H2UrlGuard();

    private void check(String url) {
        MockEnvironment env = new MockEnvironment();
        if (url != null) {
            env.setProperty("spring.datasource.url", url);
        }
        guard.postProcessEnvironment(env, null);
    }

    @Test
    @DisplayName("should pass when no URL is set")
    void noUrl() {
        assertThatCode(() -> check(null)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("should pass for a PostgreSQL URL")
    void postgresUrl() {
        assertThatCode(() -> check("jdbc:postgresql://localhost:5432/allure")).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("should throw for an H2 URL without the flags")
    void h2WithoutFlags() {
        assertThatThrownBy(() -> check("jdbc:h2:file:./allure/db;PASSWORD=secret"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("MODE=PostgreSQL")
            .hasMessageContaining("DATABASE_TO_LOWER=TRUE")
            .hasMessageContaining(H2UrlGuard.RECOMMENDED_URL)
            .hasMessageContaining("jdbc:h2:file:./allure/db")
            .satisfies(e -> assertThat(e.getMessage()).doesNotContain("secret"));
    }

    @Test
    @DisplayName("should throw when only one flag is set")
    void oneFlag() {
        assertThatThrownBy(() -> check("jdbc:h2:mem:x;MODE=PostgreSQL")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> check("jdbc:h2:mem:x;DATABASE_TO_LOWER=TRUE")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("should pass when both flags are set in any order and case")
    void bothFlags() {
        assertThatCode(() -> check("jdbc:h2:mem:x;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE")).doesNotThrowAnyException();
        assertThatCode(() -> check("jdbc:h2:mem:x;database_to_lower=true;mode=postgresql")).doesNotThrowAnyException();
        assertThatCode(() -> check("JDBC:H2:mem:x;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;MODE=PostgreSQL"))
            .doesNotThrowAnyException();
    }
}
