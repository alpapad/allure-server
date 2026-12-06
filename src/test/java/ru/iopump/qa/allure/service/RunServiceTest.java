package ru.iopump.qa.allure.service;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import ru.iopump.qa.allure.entity.RunEntity;
import ru.iopump.qa.allure.entity.RunStatus;
import ru.iopump.qa.allure.model.PushResponse;
import ru.iopump.qa.allure.model.RunOpenRequest;
import ru.iopump.qa.allure.properties.AllureProperties;
import ru.iopump.qa.allure.properties.RunProperties;
import ru.iopump.qa.allure.repo.RunBatchRepository;
import ru.iopump.qa.allure.repo.RunRepository;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link RunService} on the real Flyway schema (H2 in PostgreSQL mode) and a real zip store in a temp folder.
 * The service does not use a transaction, so the test does not either.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(HistoryTestConfiguration.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:run-service-test;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
    "spring.flyway.enabled=true",
    "spring.jpa.hibernate.ddl-auto=validate"
})
class RunServiceTest {

    @TempDir
    Path root;

    @Autowired
    private RunRepository runs;
    @Autowired
    private RunBatchRepository batches;
    @Autowired
    private ObjectMapper mapper;
    @Autowired
    private EntityManager entityManager;

    private RunProperties properties;
    private ZipSegmentRunFileStore store;
    private RunService service;

    @BeforeEach
    void setUp() {
        runs.deleteAll();
        properties = new RunProperties();
        properties.setDir(root.resolve("runs"));
        properties.setTmpDir(root.resolve("tmp"));
        properties.setMinFreeBytes(0);
        properties.setMaxOpenRuns(1000);
        store = new ZipSegmentRunFileStore(properties);
        store.init();
        service = newService(store, new AllureProperties(null, null, null, null, null, null, null));
    }

    private RunService newService(RunFileStore fileStore, AllureProperties allureProperties) {
        return new RunService(runs, batches, fileStore, properties, allureProperties, mapper, Clock.systemUTC(),
            org.mockito.Mockito.mock(RunCompletionService.class),
            entityManager);
    }

    private RunOpenRequest request(String externalId) {
        final RunOpenRequest request = new RunOpenRequest();
        request.setPath(List.of("proj", "main"));
        request.setExternalId(externalId);
        return request;
    }

    private RunEntity open() {
        return service.openOrJoin(request(UUID.randomUUID().toString()), "ci", "http://host/").run();
    }

    private PushResponse push(UUID id, String name, String content) {
        final byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        return service.pushOne(id, name, bytes.length, new ByteArrayInputStream(bytes), null);
    }

    private static int statusOf(Runnable call) {
        try {
            call.run();
        } catch (ResponseStatusException e) {
            return e.getStatusCode().value();
        }
        return 200;
    }

    private static byte[] zip(Map<String, String> entries) throws IOException {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream out = new ZipOutputStream(bytes)) {
            for (Map.Entry<String, String> e : entries.entrySet()) {
                out.putNextEntry(new ZipEntry(e.getKey()));
                out.write(e.getValue().getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    private long segmentFiles(UUID id) throws IOException {
        final Path dir = root.resolve("runs").resolve(id.toString()).resolve("segments");
        if (!Files.isDirectory(dir)) {
            return 0;
        }
        try (Stream<Path> files = Files.list(dir)) {
            return files.count();
        }
    }

    @Test
    @DisplayName("should open a run, then join it with the same path and external id, and warn about a different expectedBatches")
    void openAndJoin() {
        final RunOpenRequest first = request("build-1");
        first.setExpectedBatches(3);
        final var created = service.openOrJoin(first, "ci", "http://host/");
        final RunOpenRequest second = request("build-1");
        second.setExpectedBatches(5);
        final var joined = service.openOrJoin(second, "other", "http://host/");

        assertThat(created.created()).isTrue();
        assertThat(created.run().getStatus()).isEqualTo(RunStatus.OPEN);
        assertThat(created.run().getCreatedBy()).isEqualTo("ci");
        assertThat(joined.created()).isFalse();
        assertThat(joined.run().getId()).isEqualTo(created.run().getId());
        assertThat(joined.run().getExpectedBatches()).as("the first value wins").isEqualTo(3);
        assertThat(joined.warnings()).containsExactly("expectedBatches differs: kept 3");
        assertThat(runs.count()).isEqualTo(1);
    }

    @Test
    @DisplayName("should keep the first executor info and warn when a later one differs")
    void executorInfoFirstWins() {
        final RunOpenRequest first = request("e1");
        first.setExecutorInfo(new RunOpenRequest.ExecutorInfo());
        first.getExecutorInfo().setName("jenkins");
        final var created = service.openOrJoin(first, "ci", "http://host/");
        final RunOpenRequest second = request("e1");
        second.setExecutorInfo(new RunOpenRequest.ExecutorInfo());
        second.getExecutorInfo().setName("gitlab");
        final var joined = service.openOrJoin(second, "ci", "http://host/");

        assertThat(created.run().getExecutorInfo()).contains("jenkins");
        assertThat(joined.run().getExecutorInfo()).contains("jenkins");
        assertThat(joined.warnings()).containsExactly("executorInfo differs: kept first");
    }

    @Test
    @DisplayName("should refuse a new run with 429 over max-open-runs, but still join an existing run")
    void maxOpenRuns() {
        properties.setMaxOpenRuns(1);
        final RunOpenRequest first = request("m1");
        service.openOrJoin(first, "ci", "http://host/");

        assertThat(statusOf(() -> service.openOrJoin(request("m2"), "ci", "http://host/"))).isEqualTo(429);
        assertThat(service.openOrJoin(first, "ci", "http://host/").created()).isFalse();
    }

    @Test
    @DisplayName("should refuse a bad path, a blank external id and a bad batch with 400")
    void openValidation() {
        final RunOpenRequest noPath = request("v1");
        noPath.setPath(List.of());
        final RunOpenRequest blankSegment = request("v2");
        blankSegment.setPath(List.of("a", " "));
        final RunOpenRequest blankId = request("  ");
        final RunOpenRequest longId = request("x".repeat(129));
        final RunOpenRequest badBatch = request("v3");
        badBatch.setBatch("a/b");
        final RunOpenRequest longPath = request("v4");
        longPath.setPath(List.of("p".repeat(200), "q".repeat(100)));

        for (RunOpenRequest bad : List.of(noPath, blankSegment, blankId, longId, badBatch, longPath)) {
            assertThat(statusOf(() -> service.openOrJoin(bad, "ci", "http://host/"))).isEqualTo(400);
        }
    }

    @Test
    @DisplayName("should give 409 for open/join and push of an ABORTED run and of an EXPIRED run")
    void deadRuns() {
        final RunEntity run = open();
        service.abort(run.getId());
        final RunOpenRequest again = request(run.getExternalId());

        assertThat(statusOf(() -> service.openOrJoin(again, "ci", "http://host/"))).isEqualTo(409);
        assertThat(statusOf(() -> push(run.getId(), "a.txt", "x"))).isEqualTo(409);

        final RunEntity expired = open();
        runs.casStatus(expired.getId(), List.of("OPEN"), "EXPIRED", java.time.Instant.now());
        assertThat(statusOf(() -> service.openOrJoin(request(expired.getExternalId()), "ci", "http://host/")))
            .isEqualTo(409);
        assertThat(statusOf(() -> push(expired.getId(), "a.txt", "x"))).isEqualTo(409);
    }

    @Test
    @DisplayName("should count distinct names exactly and not raise the counters for a replacement")
    void exactCounters() {
        final RunEntity run = open();

        final PushResponse first = push(run.getId(), "a-result.json", "{}");
        push(run.getId(), "b.txt", "bb");
        final PushResponse replaced = push(run.getId(), "a-result.json", "{\"x\":1}");

        assertThat(first.accepted()).isEqualTo(1);
        assertThat(first.replaced()).isZero();
        assertThat(replaced.replaced()).isEqualTo(1);
        final RunEntity stored = service.get(run.getId());
        assertThat(stored.getFileCount()).isEqualTo(2);
        assertThat(stored.getResultCount()).isEqualTo(1);
        assertThat(stored.getByteCount()).isPositive();
        assertThat(stored.getLastFileAt()).isNotNull();
        assertThat(store.names(run.getId())).containsExactlyInAnyOrder("a-result.json", "b.txt");
    }

    @Test
    @DisplayName("should refuse a bad file name with 400, also the reserved names")
    void badNames() {
        final RunEntity run = open();

        for (String name : List.of("..", "a/b", ".hidden", "executor.json", "ci-executor.json")) {
            assertThat(statusOf(() -> push(run.getId(), name, "x"))).as(name).isEqualTo(400);
        }
        assertThat(statusOf(() -> service.pushOne(run.getId(), "a.txt", 1, new ByteArrayInputStream(new byte[1]),
            "bad batch"))).isEqualTo(400);
        assertThat(statusOf(() -> push(UUID.randomUUID(), "a.txt", "x"))).isEqualTo(404);
    }

    @Test
    @DisplayName("should refuse with 413 a file over max-file-bytes: by Content-Length and by the counted stream")
    void maxFileBytes() throws IOException {
        properties.setMaxFileBytes(10);
        final RunEntity run = open();

        assertThat(statusOf(() -> service.pushOne(run.getId(), "a.txt", 11, new ByteArrayInputStream(new byte[11]),
            null))).isEqualTo(413);
        assertThat(statusOf(() -> service.pushOne(run.getId(), "a.txt", -1, new ByteArrayInputStream(new byte[11]),
            null))).as("chunked body without Content-Length").isEqualTo(413);
        assertThat(push(run.getId(), "ok.txt", "0123456789").accepted()).isEqualTo(1);
        assertThat(segmentFiles(run.getId())).isEqualTo(1);
        try (Stream<Path> tmp = Files.list(root.resolve("tmp"))) {
            assertThat(tmp.toList()).as("no temp file is left").isEmpty();
        }
    }

    @Test
    @DisplayName("should refuse with 413 over max-files and over max-bytes, and leave no segment for the refused push")
    void runLimitsLeaveNoSegment() throws IOException {
        properties.setMaxFiles(1);
        final RunEntity run = open();
        push(run.getId(), "a.txt", "x");

        assertThat(statusOf(() -> push(run.getId(), "b.txt", "x"))).isEqualTo(413);
        assertThat(segmentFiles(run.getId())).as("the refused segment is deleted").isEqualTo(1);
        assertThat(store.names(run.getId())).containsExactly("a.txt");
        assertThat(push(run.getId(), "a.txt", "y").replaced()).as("a replacement needs no new name").isEqualTo(1);

        properties.setMaxFiles(100);
        properties.setMaxBytes(service.get(run.getId()).getByteCount());
        assertThat(statusOf(() -> push(run.getId(), "c.txt", "x"))).isEqualTo(413);
        assertThat(store.names(run.getId())).doesNotContain("c.txt");
    }

    @Test
    @DisplayName("should refuse with 507 when the free space is below min-free-bytes, and when the total limit is reached")
    void diskFull() {
        final RunEntity run = open();
        properties.setMinFreeBytes(Long.MAX_VALUE);

        assertThatThrownBy(() -> push(run.getId(), "a.txt", "x")).isInstanceOf(RunStorageFullException.class);

        properties.setMinFreeBytes(0);
        push(run.getId(), "b.txt", "x");
        properties.setMaxTotalBytes(1);
        assertThatThrownBy(() -> push(run.getId(), "c.txt", "x")).isInstanceOf(RunStorageFullException.class);
    }

    @Test
    @DisplayName("should delete the files again when an ABORTED run is aborted a second time")
    void secondAbortDeletesAgain() throws IOException {
        final RunEntity run = open();
        service.abort(run.getId());
        final Path dir = root.resolve("runs").resolve(run.getId().toString()).resolve("segments");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("000001-x.zip"), "left over");

        final RunEntity again = service.abort(run.getId());

        assertThat(again.getStatus()).isEqualTo(RunStatus.ABORTED);
        assertThat(root.resolve("runs").resolve(run.getId().toString())).doesNotExist();
    }

    @Test
    @DisplayName("should leave no folder and no manifest when an abort completes between the first check and the lock")
    void abortBetweenCheckAndLock() {
        final RunEntity run = open();
        final RunService[] holder = new RunService[1];
        final ZipSegmentRunFileStore racing = new ZipSegmentRunFileStore(properties) {
            @Override
            public void ensureLoaded(UUID runId, java.util.function.Consumer<RunCounts> onLoaded) {
                // The abort runs after the status check of the push and before its read lock.
                holder[0].abort(runId);
                super.ensureLoaded(runId, onLoaded);
            }
        };
        racing.init();
        holder[0] = newService(racing, new AllureProperties(null, null, null, null, null, null, null));

        final int code = statusOf(() -> holder[0].pushOne(run.getId(), "a.txt", 1,
            new ByteArrayInputStream(new byte[]{1}), null));

        assertThat(code).isEqualTo(409);
        assertThat(root.resolve("runs").resolve(run.getId().toString())).doesNotExist();
        assertThat(racing.hasManifest(run.getId())).as("manifest of a dead run is removed").isFalse();
        assertThat(runs.findById(run.getId()).orElseThrow().getFileCount()).isZero();
    }

    @Test
    @DisplayName("should give 400 for a path segment '.', '..' or with a slash, a backslash or a control character")
    void badPathSegments() {
        for (String segment : new String[]{".", "..", "a/b", "a\\b", "a\u0000b"}) {
            final RunOpenRequest request = request(UUID.randomUUID().toString());
            request.setPath(List.of("proj", segment));
            assertThat(statusOf(() -> service.openOrJoin(request, "ci", "http://host/")))
                .as("segment %s", segment.replace("\u0000", "<NUL>")).isEqualTo(400);
        }
    }

    @Test
    @DisplayName("should give 400 and store nothing when the body is empty but Content-Length is not")
    void emptyBodyWithLength() {
        final RunEntity run = open();

        final int code = statusOf(() -> service.pushOne(run.getId(), "a.txt", 5,
            new ByteArrayInputStream(new byte[0]), null));

        assertThat(code).isEqualTo(400);
        assertThat(store.names(run.getId())).isEmpty();
    }

    @Test
    @DisplayName("should abort a run: status ABORTED, files deleted, and a second abort gives the same run")
    void abortIdempotent() throws IOException {
        final RunEntity run = open();
        push(run.getId(), "a.txt", "x");

        final RunEntity aborted = service.abort(run.getId());
        final RunEntity again = service.abort(run.getId());

        assertThat(aborted.getStatus()).isEqualTo(RunStatus.ABORTED);
        assertThat(again.getStatus()).isEqualTo(RunStatus.ABORTED);
        assertThat(root.resolve("runs").resolve(run.getId().toString())).doesNotExist();
        assertThat(statusOf(() -> service.abort(UUID.randomUUID()))).isEqualTo(404);
    }

    @Test
    @DisplayName("should store the files of an archive, remove allure-results/, and reject a bad entry")
    void archiveWithBadEntry() throws IOException {
        final RunEntity run = open();
        final Map<String, String> entries = new LinkedHashMap<>();
        entries.put("allure-results/a-result.json", "{}");
        entries.put("b-container.json", "{}");
        entries.put("../evil", "x");
        entries.put("executor.json", "{}");
        entries.put("sub/", "");
        final MockMultipartFile archive = new MockMultipartFile("archive", "r.zip", "application/zip", zip(entries));

        final PushResponse response = service.pushMany(run.getId(), null, archive, "b1");

        assertThat(response.accepted()).isEqualTo(2);
        assertThat(response.rejected()).extracting(PushResponse.RejectedEntry::name)
            .containsExactlyInAnyOrder("../evil", "executor.json");
        assertThat(store.names(run.getId())).containsExactlyInAnyOrder("a-result.json", "b-container.json");
        assertThat(service.get(run.getId()).getFileCount()).isEqualTo(2);
        assertThat(service.get(run.getId()).getResultCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("should store file parts, use the last path segment of the file name, and keep the last of two equal names")
    void fileParts() throws IOException {
        final RunEntity run = open();
        final List<MultipartFile> parts = List.of(
            new MockMultipartFile("file", "dir/one.txt", "text/plain", "1".getBytes(StandardCharsets.UTF_8)),
            new MockMultipartFile("file", "one.txt", "text/plain", "2".getBytes(StandardCharsets.UTF_8)),
            new MockMultipartFile("file", "bad name", "text/plain", "3".getBytes(StandardCharsets.UTF_8)));

        final PushResponse response = service.pushMany(run.getId(), parts, null, null);

        assertThat(response.accepted()).isEqualTo(1);
        assertThat(response.rejected()).hasSize(1);
        try (var in = store.find(run.getId(), "one.txt").orElseThrow().open()) {
            assertThat(new String(in.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo("2");
        }
    }

    @Test
    @DisplayName("should refuse a multipart push that has only rejected entries, nothing, or a non-zip archive with 400")
    void pushManyBadInput() {
        final RunEntity run = open();
        final MockMultipartFile bad = new MockMultipartFile("file", "bad name", "text/plain", new byte[]{1});
        final MockMultipartFile notZip = new MockMultipartFile("archive", "r.zip", "application/zip",
            "this is not a zip".getBytes(StandardCharsets.UTF_8));

        assertThat(statusOf(() -> service.pushMany(run.getId(), List.of(bad), null, null))).isEqualTo(400);
        assertThat(statusOf(() -> service.pushMany(run.getId(), null, null, null))).isEqualTo(400);
        assertThat(statusOf(() -> service.pushMany(run.getId(), null, notZip, null))).isEqualTo(400);
        assertThat(service.get(run.getId()).getFileCount()).isZero();
    }

    @Test
    @DisplayName("should refuse an archive over the entry limit and over the unpacked size limit with 413 (zip bomb)")
    void zipBomb() throws IOException {
        final AllureProperties small = new AllureProperties(null, new AllureProperties.Upload(1000L, 3L), null, null,
            null, null, null);
        final RunService limited = newService(store, small);
        final RunEntity run = open();
        final Map<String, String> many = new LinkedHashMap<>();
        for (int i = 0; i < 5; i++) {
            many.put("f" + i + ".txt", "x");
        }
        final MockMultipartFile tooMany = new MockMultipartFile("archive", "r.zip", "application/zip", zip(many));
        final MockMultipartFile tooBig = new MockMultipartFile("archive", "r.zip", "application/zip",
            zip(Map.of("big.txt", "a".repeat(2000))));

        assertThat(statusOf(() -> limited.pushMany(run.getId(), null, tooMany, null))).isEqualTo(413);
        assertThat(statusOf(() -> limited.pushMany(run.getId(), null, tooBig, null))).isEqualTo(413);
        assertThat(service.get(run.getId()).getFileCount()).isZero();
    }

    @Test
    @DisplayName("should keep a COMPLETED run COMPLETED and a FAILED run unchanged when a push is refused with 413")
    void refusedPushDoesNotReopen() {
        final RunEntity completed = open();
        push(completed.getId(), "a-result.json", "{}");
        runs.casStatus(completed.getId(), List.of("OPEN"), "COMPLETED", java.time.Instant.now());
        final RunEntity failed = open();
        push(failed.getId(), "b-result.json", "{}");
        runs.casStatus(failed.getId(), List.of("OPEN"), "FAILED", java.time.Instant.now());
        final java.time.Instant failedUpdated = service.get(failed.getId()).getUpdatedAt();
        properties.setMaxFileBytes(5);
        final byte[] big = "0123456789".getBytes(StandardCharsets.UTF_8);

        assertThat(statusOf(() -> service.pushOne(completed.getId(), "c.txt", big.length,
            new ByteArrayInputStream(big), null))).isEqualTo(413);
        assertThat(statusOf(() -> service.pushOne(failed.getId(), "c.txt", big.length,
            new ByteArrayInputStream(big), null))).isEqualTo(413);
        assertThat(statusOf(() -> service.pushMany(failed.getId(), List.of(), null, null))).isEqualTo(400);

        assertThat(service.get(completed.getId()).getStatus()).isEqualTo(RunStatus.COMPLETED);
        assertThat(service.get(completed.getId()).getReopenedAt()).isNull();
        assertThat(service.get(failed.getId()).getStatus()).isEqualTo(RunStatus.FAILED);
        assertThat(service.get(failed.getId()).getUpdatedAt()).isEqualTo(failedUpdated);

        properties.setMaxFileBytes(1000);
        push(completed.getId(), "d.txt", "ok");
        assertThat(service.get(completed.getId()).getStatus()).as("a stored push re-opens").isEqualTo(RunStatus.OPEN);
    }

    @Test
    @DisplayName("should rebuild the counters from the segments the first time a run is used after a restart")
    void countersRebuiltAfterRestart() {
        final RunEntity run = open();
        push(run.getId(), "a.txt", "x");
        push(run.getId(), "b-result.json", "x");
        // a counter that is wrong, as after a crash between the segment and the counter update
        runs.setCounters(run.getId(), 0, 0, 0);

        final ZipSegmentRunFileStore restarted = new ZipSegmentRunFileStore(properties);
        final RunService afterRestart = newService(restarted,
            new AllureProperties(null, null, null, null, null, null, null));
        afterRestart.pushOne(run.getId(), "c.txt", 1, new ByteArrayInputStream(new byte[]{1}), null);

        final RunEntity stored = service.get(run.getId());
        assertThat(stored.getFileCount()).isEqualTo(3);
        assertThat(stored.getResultCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("should list runs newest first with the filters and at most 200")
    void list() throws InterruptedException {
        final RunEntity first = open();
        Thread.sleep(5);
        final RunEntity second = open();
        service.abort(first.getId());

        assertThat(service.list(null, null, null)).extracting(RunEntity::getId)
            .containsExactly(second.getId(), first.getId());
        assertThat(service.list("proj/main", null, RunStatus.OPEN)).extracting(RunEntity::getId)
            .containsExactly(second.getId());
        assertThat(service.list(null, first.getExternalId(), null)).extracting(RunEntity::getId)
            .containsExactly(first.getId());
        assertThat(service.list("other", null, null)).isEmpty();
    }
}
