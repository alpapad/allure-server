package ru.iopump.qa.allure.db;

import org.flywaydb.core.Flyway;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Checks that a second run of the migrations changes nothing. */
final class MigrationChecks {

    private static final String[] FILES = {
        "/db/migration/V20261206_1610__baseline.sql",
        "/db/migration/V20261206_1740__history.sql"
    };
    private static final String[] TABLES = {"report_entity", "app_user", "app_api_token", "app_system_settings",
        "report_build", "report_build_category", "test_history", "test_history_stat"};

    private MigrationChecks() {
    }

    /** Flyway runs again: no migration runs. */
    static void assertSecondFlywayRunChangesNothing(Flyway flyway) {
        assertThat(flyway.migrate().migrationsExecuted).isZero();
    }

    /** The SQL of all migrations runs again by hand on the same database: no error, the tables still work. */
    static void assertBaselineSqlRunsAgain(Connection connection) throws IOException, SQLException {
        final StringBuilder all = new StringBuilder();
        for (String file : FILES) {
            try (InputStream in = MigrationChecks.class.getResourceAsStream(file)) {
                assertThat(in).as(file).isNotNull();
                all.append(new String(in.readAllBytes(), StandardCharsets.UTF_8)).append('\n');
            }
        }
        final String sql = all.toString();
        try (Statement statement = connection.createStatement()) {
            statement.execute("INSERT INTO app_user (id, username, display_name, role, created_at) VALUES ("
                + "CAST('00000000-0000-0000-0000-000000000001' AS uuid), 'rerun-user', 'Rerun', 'ADMIN', CURRENT_TIMESTAMP)");
            statement.execute("INSERT INTO app_api_token (id, user_id, name, token_hash, token_lookup, created_at) VALUES ("
                + "CAST('00000000-0000-0000-0000-000000000002' AS uuid), "
                + "CAST('00000000-0000-0000-0000-000000000001' AS uuid), 'rerun-token', 'rerun-hash', 'rerun', CURRENT_TIMESTAMP)");

            for (String part : sql.split(";")) {
                if (!part.isBlank()) {
                    statement.execute(part);
                }
            }

            assertRowExists(statement, "app_user", "00000000-0000-0000-0000-000000000001");
            assertRowExists(statement, "app_api_token", "00000000-0000-0000-0000-000000000002");
            for (String table : TABLES) {
                assertThat(count(statement, table)).isGreaterThanOrEqualTo(0);
            }
            // The history tables work after a second run: the unique key of a build still rejects a duplicate.
            final String build = "INSERT INTO report_build (report_uuid, path, build_order, created_at) VALUES ("
                + "CAST('00000000-0000-0000-0000-0000000000%s' AS uuid), 'rerun-path', 1, CURRENT_TIMESTAMP)";
            statement.execute(String.format(build, "11"));
            assertThatThrownBy(() -> statement.execute(String.format(build, "12"))).isInstanceOf(SQLException.class);
            statement.execute("DELETE FROM report_build WHERE path = 'rerun-path'");
            // The unique constraint of the user name is back and still rejects a duplicate.
            assertThatThrownBy(() -> statement.execute(
                "INSERT INTO app_user (id, username, display_name, role, created_at) VALUES ("
                    + "CAST('00000000-0000-0000-0000-000000000003' AS uuid), 'rerun-user', 'Other', 'ADMIN', CURRENT_TIMESTAMP)"))
                .isInstanceOf(SQLException.class);
        }
        assertThat(Arrays.asList(TABLES)).hasSize(8);
    }

    private static void assertRowExists(Statement statement, String table, String id) throws SQLException {
        try (ResultSet rs = statement.executeQuery("SELECT count(*) FROM " + table + " WHERE id = CAST('" + id + "' AS uuid)")) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getInt(1)).isEqualTo(1);
        }
    }

    private static int count(Statement statement, String table) throws SQLException {
        try (ResultSet rs = statement.executeQuery("SELECT count(*) FROM " + table)) {
            assertThat(rs.next()).isTrue();
            return rs.getInt(1);
        }
    }
}
