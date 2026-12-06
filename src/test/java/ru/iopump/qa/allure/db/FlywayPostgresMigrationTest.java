package ru.iopump.qa.allure.db;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import javax.sql.DataSource;
import java.sql.Connection;

/**
 * Flyway makes the schema on an empty PostgreSQL and Hibernate validates it. Skipped when Docker is not available.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@TestPropertySource(properties = {
    "spring.jpa.database=postgresql",
    "spring.flyway.enabled=true",
    "spring.jpa.hibernate.ddl-auto=validate",
    "gg.jte.development-mode=false",
    "gg.jte.use-precompiled-templates=true"
})
class FlywayPostgresMigrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @Autowired
    private Flyway flyway;

    @Autowired
    private DataSource dataSource;

    @Test
    @DisplayName("should migrate an empty PostgreSQL and validate it with Hibernate, and a second run changes nothing")
    void migrateValidateAndRunAgain() throws Exception {
        MigrationChecks.assertSecondFlywayRunChangesNothing(flyway);
        try (Connection connection = dataSource.getConnection()) {
            MigrationChecks.assertBaselineSqlRunsAgain(connection);
        }
    }
}
