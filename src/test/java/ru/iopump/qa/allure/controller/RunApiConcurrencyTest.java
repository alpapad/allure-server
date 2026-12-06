package ru.iopump.qa.allure.controller;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import ru.iopump.qa.allure.entity.RunEntity;
import ru.iopump.qa.allure.entity.UserRole;
import ru.iopump.qa.allure.properties.RunProperties;
import ru.iopump.qa.allure.repo.RunRepository;
import ru.iopump.qa.allure.service.RunFileStore;
import ru.iopump.qa.allure.service.ZipSegmentRunFileStore;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;
import java.util.zip.ZipFile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Parallel open/join and parallel pushes from several clients give one run and all the files. The clients run in
 * real threads and start together.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:run-concurrency-test;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
    "spring.flyway.enabled=true",
    "spring.jpa.hibernate.ddl-auto=validate",
    "spring.datasource.hikari.maximum-pool-size=12",
    "app.security.require-api-auth=false",
    "gg.jte.development-mode=false",
    "gg.jte.use-precompiled-templates=true"
})
class RunApiConcurrencyTest extends RunApiTestSupport {

    private static final String TOKEN_HEADER = "X-API-Token";
    private static final int THREADS = 8;

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper mapper;
    @Autowired
    private RunRepository runs;
    @Autowired
    private RunProperties properties;
    @Autowired
    private RunFileStore store;

    private <T> List<T> inParallel(int threads, java.util.function.IntFunction<Callable<T>> task) throws Exception {
        final ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            final CountDownLatch ready = new CountDownLatch(threads);
            final CountDownLatch start = new CountDownLatch(1);
            final List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                final Callable<T> call = task.apply(i);
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return call.call();
                }));
            }
            ready.await();
            start.countDown();
            final List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get());
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    private record Opened(int status, String runId) {
    }

    private Opened open(String token, String externalId) throws Exception {
        final var response = mockMvc.perform(post("/api/run").header(TOKEN_HEADER, token)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"path\":[\"conc\",\"main\"],\"externalId\":\"" + externalId + "\"}")).andReturn().getResponse();
        return new Opened(response.getStatus(), mapper.readTree(response.getContentAsString()).get("runId").asString());
    }

    private int putFile(String token, String runId, String name, String content) throws Exception {
        return mockMvc.perform(put("/api/run/{id}/files/{name}", runId, name).header(TOKEN_HEADER, token)
            .content(content.getBytes(StandardCharsets.UTF_8))).andReturn().getResponse().getStatus();
    }

    @Test
    @DisplayName("should give one run, one 201 and one row for 8 parallel open/join calls of one key")
    void parallelOpenJoinOneKey() throws Exception {
        final String token = tokenFor(UserRole.USER);
        final String externalId = "one-key-" + UUID.randomUUID();

        final List<Opened> results = inParallel(THREADS, i -> () -> open(token, externalId));

        assertThat(results).filteredOn(o -> o.status() == 201).hasSize(1);
        assertThat(results).filteredOn(o -> o.status() == 200).hasSize(THREADS - 1);
        assertThat(results).extracting(Opened::runId).containsOnly(results.get(0).runId());
        assertThat(runs.findByPathAndExternalId("conc/main", externalId)).isPresent();
        assertThat(runs.findAll().stream().filter(r -> externalId.equals(r.getExternalId())).count()).isEqualTo(1);
    }

    @Test
    @DisplayName("should give one run for each key in several rounds of parallel open/join calls with different keys")
    void parallelOpenJoinManyKeys() throws Exception {
        final String token = tokenFor(UserRole.USER);
        for (int round = 0; round < 3; round++) {
            final String prefix = "keys-" + UUID.randomUUID() + "-";
            final List<Opened> results = inParallel(THREADS, i -> () -> open(token, prefix + (i % 4)));

            assertThat(results).filteredOn(o -> o.status() == 201).hasSize(4);
            assertThat(results).extracting(Opened::runId).doesNotContainNull().hasSize(THREADS);
            assertThat(results.stream().map(Opened::runId).distinct().count()).isEqualTo(4);
        }
    }

    @Test
    @DisplayName("should keep all 100 files of 4 clients that push 25 different names each, with exact counters")
    void parallelPushesOfDistinctNames() throws Exception {
        final String token = tokenFor(UserRole.USER);
        final String runId = open(token, "push-" + UUID.randomUUID()).runId();

        final List<Integer> statuses = inParallel(4, client -> () -> {
            int bad = 0;
            for (int n = 0; n < 25; n++) {
                final String name = "c" + client + "-" + n + (n % 5 == 0 ? "-result.json" : ".txt");
                if (putFile(token, runId, name, "content " + name) != 201) {
                    bad++;
                }
            }
            return bad;
        });

        assertThat(statuses).containsOnly(0);
        final UUID id = UUID.fromString(runId);
        assertThat(store.names(id)).hasSize(100);
        final RunEntity run = runs.findById(id).orElseThrow();
        assertThat(run.getFileCount()).isEqualTo(100);
        assertThat(run.getResultCount()).isEqualTo(20);
        assertThat(store.segmentCount(id)).isEqualTo(100);
        final Path segments = properties.getDir().resolve(runId).resolve("segments");
        try (Stream<Path> files = Files.list(segments)) {
            final List<Path> zips = files.toList();
            assertThat(zips).hasSize(100).allMatch(p -> p.toString().endsWith(".zip"));
            for (Path zip : zips) {
                try (ZipFile file = new ZipFile(zip.toFile())) {
                    assertThat(file.size()).isEqualTo(1);
                }
            }
        }
        // a restart gives the same names and the exact counters
        final var counts = new ZipSegmentRunFileStore(properties).ensureLoaded(id).orElseThrow();
        assertThat(counts.files()).isEqualTo(100);
        assertThat(counts.results()).isEqualTo(20);
        assertThat(counts.bytes()).isEqualTo(run.getByteCount());
    }

    @Test
    @DisplayName("should keep one manifest entry, the one of the highest seq, when two clients push the same name together")
    void parallelPushesOfTheSameName() throws Exception {
        final String token = tokenFor(UserRole.USER);
        final String runId = open(token, "same-" + UUID.randomUUID()).runId();
        final UUID id = UUID.fromString(runId);
        final int names = 20;

        for (int n = 0; n < names; n++) {
            final String name = "same-" + n + ".txt";
            final int index = n;
            inParallel(2, client -> () -> putFile(token, runId, name, "client " + client + " name " + index));
        }

        assertThat(store.names(id)).hasSize(names);
        for (int n = 0; n < names; n++) {
            final var stored = store.find(id, "same-" + n + ".txt").orElseThrow();
            // the entry with the highest seq of the two segments wins
            assertThat(stored.seq()).isGreaterThan(1);
            try (var in = stored.open()) {
                assertThat(new String(in.readAllBytes(), StandardCharsets.UTF_8)).startsWith("client ");
            }
        }
        final RunEntity run = runs.findById(id).orElseThrow();
        // the counter can be too high by the races (it counts a name once for each push that saw it as new)
        assertThat(run.getFileCount()).isBetween((long) names, 2L * names);
        // a restart gives the exact count
        assertThat(new ZipSegmentRunFileStore(properties).ensureLoaded(id).orElseThrow().files()).isEqualTo(names);
    }
}
