package ru.iopump.qa.allure.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import ru.iopump.qa.allure.entity.RunEntity;
import ru.iopump.qa.allure.entity.RunStatus;
import ru.iopump.qa.allure.model.RunOpenRequest;
import ru.iopump.qa.allure.properties.AllureProperties;
import ru.iopump.qa.allure.properties.RunProperties;
import ru.iopump.qa.allure.repo.RunRepository;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The run queries on a real PostgreSQL: the optional filters of the list ({@code :param is null}), the atomic counter
 * update and the compare-and-set of the status. Skipped when Docker is not available.
 */
@Testcontainers(disabledWithoutDocker = true)
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(HistoryTestConfiguration.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@TestPropertySource(properties = {
    "spring.jpa.database=postgresql",
    "spring.flyway.enabled=true",
    "spring.jpa.hibernate.ddl-auto=validate"
})
class RunServicePostgresTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @TempDir
    Path root;

    @Autowired
    private RunRepository runs;
    @Autowired
    private ObjectMapper mapper;

    @Test
    @DisplayName("should open, push, list with optional filters, join, and abort on PostgreSQL")
    void runLifecycle() {
        final RunProperties properties = new RunProperties();
        properties.setDir(root.resolve("runs"));
        properties.setTmpDir(root.resolve("tmp"));
        properties.setMinFreeBytes(0);
        final ZipSegmentRunFileStore store = new ZipSegmentRunFileStore(properties);
        store.init();
        final RunService service = new RunService(runs, store, properties,
            new AllureProperties(null, null, null, null, null, null, null), mapper);
        final RunOpenRequest request = new RunOpenRequest();
        request.setPath(List.of("pg", "main"));
        request.setExternalId("pg-1");
        request.setExecutorInfo(new RunOpenRequest.ExecutorInfo());

        final RunEntity run = service.openOrJoin(request, "ci", "http://host/").run();
        final var joined = service.openOrJoin(request, "ci", "http://host/");
        service.pushOne(run.getId(), "a-result.json", 2, new ByteArrayInputStream(new byte[]{'{', '}'}), "b1");

        assertThat(joined.created()).isFalse();
        assertThat(joined.run().getId()).isEqualTo(run.getId());
        final RunEntity stored = service.get(run.getId());
        assertThat(stored.getFileCount()).isEqualTo(1);
        assertThat(stored.getResultCount()).isEqualTo(1);
        assertThat(service.list(null, null, null)).extracting(RunEntity::getId).contains(run.getId());
        assertThat(service.list("pg/main", "pg-1", RunStatus.OPEN)).extracting(RunEntity::getId)
            .containsExactly(run.getId());
        assertThat(service.list("pg/main", null, RunStatus.ABORTED)).isEmpty();
        assertThat(service.abort(run.getId()).getStatus()).isEqualTo(RunStatus.ABORTED);
        assertThat(service.abort(run.getId()).getStatus()).isEqualTo(RunStatus.ABORTED);
    }
}
