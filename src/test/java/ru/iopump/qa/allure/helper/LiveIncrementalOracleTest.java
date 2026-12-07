package ru.iopump.qa.allure.helper;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.mock.web.MockHttpServletRequest;
import ru.iopump.qa.allure.config.LiveArchiveResolver;
import ru.iopump.qa.allure.properties.AllureProperties;
import ru.iopump.qa.allure.properties.LiveMode;
import ru.iopump.qa.allure.properties.RunProperties;
import ru.iopump.qa.allure.service.LiveAttachments;
import ru.iopump.qa.allure.service.LiveRenderService;
import ru.iopump.qa.allure.service.LiveVersionStore;
import ru.iopump.qa.allure.service.RunFileStore.NamedSource;
import ru.iopump.qa.allure.service.RunFileStore.Staged;
import ru.iopump.qa.allure.service.ZipEntryResource;
import ru.iopump.qa.allure.service.ZipSegmentRunFileStore;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Oracle of the incremental live render: the same pushes are rendered in the full mode (copies of the
 * attachments, real files) and in the incremental mode (placeholders, a map of the sources). Everything except the
 * attachment entries must be equal, and the attachments must come from the run segments.
 */
class LiveIncrementalOracleTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Runnable ACCEPT = () -> {
    };
    private static final String ATT = "data/attachments/";
    private static final String MAP = "data/live-attachments.json";

    @TempDir
    Path root;

    private final UUID run = UUID.randomUUID();
    private ZipSegmentRunFileStore segments;
    private LiveVersionStore incVersions;
    private LiveVersionStore fullVersions;
    private LiveAttachments attachments;
    private LiveReportGenerator generator;
    private int pushes;

    private void setUp() {
        final RunProperties incProps = new RunProperties();
        incProps.setDir(root.resolve("runs"));
        incProps.setTmpDir(root.resolve("tmp"));
        segments = new ZipSegmentRunFileStore(incProps);
        incVersions = new LiveVersionStore(incProps);
        final RunProperties fullProps = new RunProperties();
        fullProps.setDir(root.resolve("runs-full"));
        fullVersions = new LiveVersionStore(fullProps);
        attachments = new LiveAttachments(incVersions, segments, JsonMapper.builder().build());
        generator = new LiveReportGenerator(
            new AllureProperties(null, null, null, null, new ClassPathResource("static/icon.svg"), "Oracle"),
            List.of());
    }

    @Test
    @DisplayName("should give the same report in both modes and serve the attachments from the run segments")
    void incrementalEqualsFull() throws IOException {
        setUp();
        final String r1 = uuid(1);
        final String r2 = uuid(2);
        final String r3 = uuid(3);
        final String r4 = uuid(4);
        final byte[] big = new byte[150_000];
        new Random(7).nextBytes(big);
        final byte[] png = withHead(big, new byte[] {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10});

        // step 1: some results and their attachments
        push(Map.of(
            r1 + "-result.json", result(r1, "h1", "passed", 1000, "log-1.txt", "text/plain"),
            "log-1.txt", "hello one".getBytes(StandardCharsets.UTF_8),
            r2 + "-result.json", result(r2, "h2", "failed", 2000, uuid(22) + "-attachment.png", "image/png"),
            uuid(22) + "-attachment.png", png,
            r3 + "-result.json", result(r3, "h3", "passed", 3000, null, null)));
        compare(1);

        // step 2: a result whose attachment file arrives later
        push(Map.of(r4 + "-result.json", result(r4, "h4", "passed", 4000, "late.txt", "text/plain")));
        compare(2);
        // A version younger than the keep time is not deleted.
        incVersions.deleteOlder(run, 1, Instant.now().minus(Duration.ofMinutes(15)));
        assertThat(incVersions.zipPath(run, 1)).exists();

        // step 3: the late attachment, a retry of h1 and a late container for r1
        final String retry = uuid(5);
        push(Map.of(
            "late.txt", "arrived later".getBytes(StandardCharsets.UTF_8),
            retry + "-result.json", result(retry, "h1", "passed", 5000, null, null),
            uuid(6) + "-container.json", container(uuid(6), r1),
            "categories.json", "[{\"name\":\"first\",\"matchedStatuses\":[\"failed\"]}]".getBytes(StandardCharsets.UTF_8)));
        compare(3);

        // step 4: a global file changes
        push(Map.of(
            "categories.json", "[{\"name\":\"second\",\"matchedStatuses\":[\"failed\",\"passed\"]}]"
                .getBytes(StandardCharsets.UTF_8),
            "environment.properties", "stage=test".getBytes(StandardCharsets.UTF_8)));
        compare(4);

        // an attachment of an older version is served from the run segments after newer versions exist
        assertThat(attachmentSources(1)).isNotEmpty();
        for (String source : attachmentSources(1)) {
            assertThat(attachments.open(run, 1, ATT + source)).isPresent();
        }
        // the full mode passes no age bound: only the count decides, so the young versions go too
        fullVersions.deleteOlder(run, 1, null);
        assertThat(fullVersions.zipPath(run, 1)).doesNotExist();
        assertThat(fullVersions.zipPath(run, 4)).exists();
        // a deleted version: the attachment and the test case come from the newest version, other paths do not
        incVersions.delete(run, 1);
        final DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
        beans.registerSingleton("versions", incVersions);
        beans.registerSingleton("attachments", attachments);
        final LiveArchiveResolver resolver = new LiveArchiveResolver(
            beans.getBeanProvider(LiveVersionStore.class), beans.getBeanProvider(LiveAttachments.class));
        final String source = attachmentSources(4).iterator().next();
        final Resource viaOld = resolve(resolver, "/" + run + "/v1/" + ATT + source);
        assertThat(viaOld).isNotNull();
        assertThat(viaOld.getFilename()).isEqualTo(source);
        final String testCase = entryNames(incVersions.zipPath(run, 4)).stream()
            .filter(n -> n.startsWith("data/test-cases/")).findFirst().orElseThrow();
        assertThat(resolve(resolver, "/" + run + "/v1/" + testCase)).isNotNull();
        assertThat(resolve(resolver, "/" + run + "/v1/data/packages.json")).isNull();
        assertThat(resolve(resolver, "/" + run + "/v1/index.html")).isNull();
        // the stored name never comes from the request
        assertThat(resolve(resolver, "/" + run + "/v1/" + ATT + r1 + "-result.json")).isNull();
    }

    private static Resource resolve(LiveArchiveResolver resolver, String path) {
        return resolver.resolveResource(new MockHttpServletRequest("GET", path), path, List.of(), null);
    }

    private void compare(int k) throws IOException {
        final Path full = render(k, LiveMode.FULL);
        final Path inc = render(k, LiveMode.INCREMENTAL);
        final Set<String> fullNames = entryNames(full);
        final Set<String> incNames = entryNames(inc);

        // (a) the same entries, except the attachments and the map
        final Set<String> fullRest = new TreeSet<>(fullNames);
        fullRest.removeIf(n -> n.startsWith(ATT));
        final Set<String> incRest = new TreeSet<>(incNames);
        assertThat(incRest).contains(MAP);
        incRest.remove(MAP);
        assertThat(incNames).noneMatch(n -> n.startsWith(ATT));
        assertThat(fullNames).anyMatch(n -> n.startsWith(ATT));
        assertThat(incRest).isEqualTo(fullRest);

        // (b) the same bytes
        try (ZipFile a = new ZipFile(full.toFile()); ZipFile b = new ZipFile(inc.toFile())) {
            for (String name : fullRest) {
                assertThat(normalize(name, read(b, name))).as("entry %s of step %d", name, k)
                    .isEqualTo(normalize(name, read(a, name)));
            }
        }

        // (c) each source in the map gives the same bytes and the file name of the source
        final Set<String> sources = attachmentSources(k);
        final Set<String> fullSources = new TreeSet<>();
        fullNames.stream().filter(n -> n.startsWith(ATT)).forEach(n -> fullSources.add(n.substring(ATT.length())));
        assertThat(sources).isEqualTo(fullSources);
        try (ZipFile a = new ZipFile(full.toFile())) {
            for (String source : sources) {
                final ZipEntryResource resource = attachments.open(run, k, ATT + source).orElseThrow();
                assertThat(resource.getFilename()).isEqualTo(source);
                try (InputStream in = resource.getInputStream()) {
                    assertThat(in.readAllBytes()).as("source %s", source).isEqualTo(readBytes(a, ATT + source));
                }
            }
        }
        assertThat(attachments.open(run, k, ATT + "unknown.txt")).isEmpty();
        final String testCase = incRest.stream().filter(n -> n.startsWith("data/test-cases/")).findFirst().orElseThrow();
        assertThat(attachments.open(run, k, ATT + "../" + testCase)).isEmpty();
        assertThat(attachments.open(run, k, testCase)).isEmpty();
        assertThat(attachments.open(run, k, ATT + uuid(1) + "-result.json")).isEmpty();
        assertThat(attachments.open(run, k, ATT + "categories.json")).isEmpty();
        assertThat(attachments.open(run, k + 100, ATT + sources.stream().findFirst().orElse("x"))).isEmpty();

        // (d) stability: the names of the render before are all in this render
        if (k > 1) {
            assertThat(incRest).containsAll(previousNames.stream().filter(n -> n.startsWith("data/test-cases/"))
                .toList());
            assertThat(sources).containsAll(attachmentSourcesOf(k - 1));
        }
        previousNames = incRest;
    }


    /**
     * The only difference of two full generations of the same input is the order of some lists (for example the
     * children of the timeline and the severity widget: a group order that the generator does not fix). Each array
     * of objects that all have a {@code uid} is sorted by uid. The values stay the same. Any other entry is not
     * changed.
     */
    private static String normalize(String name, String content) throws IOException {
        if (name.endsWith(".csv")) {
            // Rows with equal values come in an order that is not fixed. The header line stays first.
            final List<String> lines = new ArrayList<>(List.of(content.split("\\R", -1)));
            final String header = lines.isEmpty() ? "" : lines.remove(0);
            java.util.Collections.sort(lines);
            return header + "\n" + String.join("\n", lines);
        }
        if (!name.endsWith(".json")) {
            return content;
        }
        return JSON.writeValueAsString(sorted(JSON.readTree(content)));
    }

    private static com.fasterxml.jackson.databind.JsonNode sorted(com.fasterxml.jackson.databind.JsonNode node) {
        if (node.isObject()) {
            final ObjectNode copy = JSON.createObjectNode();
            node.fields().forEachRemaining(field -> copy.set(field.getKey(), sorted(field.getValue())));
            return copy;
        }
        if (node.isArray()) {
            final List<com.fasterxml.jackson.databind.JsonNode> items = new ArrayList<>();
            node.forEach(item -> items.add(sorted(item)));
            if (!items.isEmpty() && items.stream().allMatch(i -> i.isObject() && i.has("uid"))) {
                items.sort(java.util.Comparator.comparing(i -> i.path("uid").asText()));
            }
            final ArrayNode copy = JSON.createArrayNode();
            items.forEach(copy::add);
            return copy;
        }
        return node;
    }

    private Set<String> previousNames = Set.of();

    private Set<String> attachmentSources(int k) throws IOException {
        return attachmentSourcesOf(k);
    }

    private Set<String> attachmentSourcesOf(int k) throws IOException {
        try (ZipFile zip = new ZipFile(incVersions.zipPath(run, k).toFile())) {
            final Map<String, String> map = JSON.readValue(read(zip, MAP),
                new com.fasterxml.jackson.core.type.TypeReference<TreeMap<String, String>>() {
                });
            return new TreeSet<>(map.keySet());
        }
    }

    private Path render(int k, LiveMode mode) throws IOException {
        final Path dir = Files.createTempDirectory(root, "mat-");
        final boolean inc = mode == LiveMode.INCREMENTAL;
        if (inc) {
            segments.materialize(run, dir, LiveRenderService::isRealCopy);
        } else {
            segments.materialize(run, dir);
        }
        final LiveVersionStore versions = inc ? incVersions : fullVersions;
        versions.ensureDir(run);
        final byte[] liveRun = ("{\"version\":" + k + "}").getBytes(StandardCharsets.UTF_8);
        return generator.generate(versions.zipPath(run, k), List.of(dir), Map.of("data/live-run.json", liveRun), mode);
    }

    private void push(Map<String, byte[]> files) throws IOException {
        final List<NamedSource> sources = new ArrayList<>();
        for (Map.Entry<String, byte[]> file : files.entrySet()) {
            final Path tmp = Files.createTempFile(root, "src-", ".tmp");
            Files.write(tmp, file.getValue());
            sources.add(new NamedSource(file.getKey(), tmp, file.getValue().length));
        }
        try (Staged staged = segments.stage(run, "b" + (++pushes), sources, ACCEPT)) {
            segments.commit(staged);
        }
    }

    private static byte[] result(String uuid, String historyId, String status, long start, String source,
                                 String type) throws IOException {
        final ObjectNode result = JSON.createObjectNode();
        result.put("uuid", uuid);
        result.put("historyId", historyId);
        result.put("fullName", "oracle." + historyId);
        result.put("name", historyId);
        result.put("status", status);
        result.put("stage", "finished");
        result.put("start", start);
        result.put("stop", start + 10);
        if (source != null) {
            final ArrayNode list = result.putArray("attachments");
            list.addObject().put("name", "att").put("source", source).put("type", type);
        }
        return JSON.writeValueAsBytes(result);
    }

    private static byte[] container(String uuid, String child) throws IOException {
        final ObjectNode container = JSON.createObjectNode();
        container.put("uuid", uuid);
        container.put("name", "fixtures");
        container.putArray("children").add(child);
        container.putArray("befores").addObject().put("name", "setup").put("status", "passed")
            .put("start", 900).put("stop", 950);
        return JSON.writeValueAsBytes(container);
    }

    private static String uuid(int n) {
        return String.format("00000000-0000-0000-0000-%012d", n);
    }

    private static byte[] withHead(byte[] data, byte[] head) {
        final byte[] copy = data.clone();
        System.arraycopy(head, 0, copy, 0, head.length);
        return copy;
    }

    private static Set<String> entryNames(Path zip) throws IOException {
        try (ZipFile file = new ZipFile(zip.toFile())) {
            final Set<String> names = new TreeSet<>();
            for (ZipEntry entry : Collections.list(file.entries())) {
                names.add(entry.getName());
            }
            return names;
        }
    }

    private static String read(ZipFile zip, String name) throws IOException {
        return new String(readBytes(zip, name), StandardCharsets.ISO_8859_1);
    }

    private static byte[] readBytes(ZipFile zip, String name) throws IOException {
        final ZipEntry entry = zip.getEntry(name);
        assertThat(entry).as(name).isNotNull();
        try (InputStream in = zip.getInputStream(entry)) {
            return in.readAllBytes();
        }
    }
}
