package ru.iopump.qa.allure.db;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;

import javax.sql.DataSource;
import java.sql.Connection;

/**
 * Flyway makes the schema on an empty in-memory H2 (PostgreSQL mode, lower-case names) and Hibernate validates it.
 * A started context proves migrate and validate.
 */
@SpringBootTest
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:flyway-h2-migration-test-db;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
    "spring.flyway.enabled=true",
    "spring.jpa.hibernate.ddl-auto=validate",
    "gg.jte.development-mode=false",
    "gg.jte.use-precompiled-templates=true"
})
class FlywayH2MigrationTest {

    @Autowired
    private Flyway flyway;

    @Autowired
    private DataSource dataSource;

    @Test
    @DisplayName("should migrate an empty H2 and validate it with Hibernate, and a second run changes nothing")
    void migrateValidateAndRunAgain() throws Exception {
        MigrationChecks.assertSecondFlywayRunChangesNothing(flyway);
        try (Connection connection = dataSource.getConnection()) {
            MigrationChecks.assertBaselineSqlRunsAgain(connection);
        }
    }
}
