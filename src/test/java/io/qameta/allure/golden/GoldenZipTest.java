package io.qameta.allure.golden;

import io.qameta.allure.ConfigurationBuilder;
import io.qameta.allure.ReportGenerator;
import io.qameta.allure.output.DuplicatePolicy;
import io.qameta.allure.output.ZipReportOutput;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The zip output and the folder output of the same generation (the same {@code Configuration}, the same results)
 * have the same files, byte for byte. The results have an attachment of a STORED type (png) and of a DEFLATED
 * type (txt, html). No Spring context.
 */
class GoldenZipTest {

    @TempDir
    static Path work;

    private static Path folder;
    private static Path zip;
    private static final Map<String, byte[]> FOLDER_FILES = new TreeMap<>();

    @BeforeAll
    static void generateBoth() throws Exception {
        final Path results = work.resolve("results");
        GoldenSupport.copyDirectory(goldenResults(), results);
        final byte[] png = new byte[4096];
        new Random(7).nextBytes(png);
        Files.write(results.resolve("pic-attachment.png"), png);
        Files.writeString(results.resolve("pic-result.json"), """
            {"uuid":"pic-1","historyId":"pic-h","fullName":"golden.pic","name":"pic","status":"passed",
            "stage":"finished","start":1700000000000,"stop":1700000000010,
            "attachments":[{"name":"picture","source":"pic-attachment.png","type":"image/png"}]}""",
            StandardCharsets.UTF_8);

        final Path plugins = work.resolve("plugins");
        GoldenSupport.copyPlugins(plugins);
        final ReportGenerator fork = new ReportGenerator(
            ConfigurationBuilder.bundled().withPlugins(GoldenSupport.loadPlugins(plugins)).build());

        folder = work.resolve("folder-report");
        fork.generate(folder, results);
        zip = work.resolve("zip-report.zip");
        try (ZipReportOutput out = new ZipReportOutput(zip, DuplicatePolicy.THROW)) {
            fork.generate(out, List.of(results));
            out.commit();
        }
        try (Stream<Path> files = Files.walk(folder)) {
            for (Path file : (Iterable<Path>) files.filter(Files::isRegularFile)::iterator) {
                FOLDER_FILES.put(folder.relativize(file).toString().replace('\\', '/'), Files.readAllBytes(file));
            }
        }
    }

    /**
     * The generator gives each test case and each attachment a random uid, and the uid is in the file names. So
     * the folders {@code data} and {@code widgets} are compared with the normalizer of the golden test (random
     * uids replaced by keys from the content, every other file equal byte for byte). All other files
     * ({@code index.html}, the web assets, {@code plugin/**}) must have the same names and the same bytes. The
     * files in {@code history/} have the random uids in their content: they must have the same names.
     */
    @Test
    void zipHasTheSameFilesAsTheFolder() throws IOException {
        final Path unpacked = work.resolve("unpacked");
        GoldenSupport.unzip(zip, unpacked);
        final Map<String, byte[]> zipFiles = new TreeMap<>();
        try (ZipFile file = new ZipFile(zip.toFile())) {
            for (ZipEntry entry : Collections.list(file.entries())) {
                zipFiles.put(entry.getName(), file.getInputStream(entry).readAllBytes());
            }
        }

        final GoldenReportNormalizer.Result result = new GoldenReportNormalizer().compare(folder, unpacked);
        assertThat(result.differences()).as(result.describe()).isEmpty();

        assertThat(zipFiles).as("number of files").hasSameSizeAs(FOLDER_FILES);
        assertThat(others(zipFiles.keySet())).as("names outside data and widgets").isEqualTo(others(FOLDER_FILES.keySet()));
        for (String name : others(FOLDER_FILES.keySet())) {
            // the history files have the random uids of the test cases (GoldenHistoryTest tests their content)
            if (name.startsWith("history/")) {
                assertThat(new String(zipFiles.get(name), StandardCharsets.UTF_8)).as(name).startsWith(FOLDER_FILES.get(name)[0] == '[' ? "[" : "{");
                continue;
            }
            assertThat(zipFiles.get(name)).as(name).isEqualTo(FOLDER_FILES.get(name));
        }
        assertThat(zipFiles).containsKey("index.html").containsKey("app.js").containsKey("widgets/summary.json");
        assertThat(zipFiles.keySet()).anyMatch(name -> name.startsWith("data/attachments/") && name.endsWith(".png"));
    }

    private static Set<String> others(Set<String> names) {
        return names.stream().filter(name -> !name.startsWith("data/") && !name.startsWith("widgets/"))
            .collect(Collectors.toCollection(java.util.TreeSet::new));
    }

    @Test
    void entriesFollowTheMethodRule() throws IOException {
        int stored = 0;
        int deflated = 0;
        try (ZipFile file = new ZipFile(zip.toFile())) {
            for (ZipEntry entry : Collections.list(file.entries())) {
                if (entry.getName().endsWith(".png")) {
                    assertThat(entry.getMethod()).as(entry.getName()).isEqualTo(ZipEntry.STORED);
                    stored++;
                } else if (entry.getName().endsWith(".txt") || entry.getName().endsWith(".json")
                    || entry.getName().endsWith(".html")) {
                    assertThat(entry.getMethod()).as(entry.getName()).isEqualTo(ZipEntry.DEFLATED);
                    deflated++;
                }
            }
        }
        assertThat(stored).as("png entries").isPositive();
        assertThat(deflated).as("text entries").isPositive();
    }

    @Test
    void noDuplicateNoDirectoryNoTmp() throws IOException {
        final List<String> names = new ArrayList<>();
        try (ZipFile file = new ZipFile(zip.toFile())) {
            Collections.list(file.entries()).forEach(entry -> {
                assertThat(entry.isDirectory()).as(entry.getName()).isFalse();
                names.add(entry.getName());
            });
        }
        final Set<String> unique = new HashSet<>(names);
        assertThat(names).as("entries").hasSameSizeAs(unique);
        try (Stream<Path> files = Files.list(work)) {
            assertThat(files.map(p -> p.getFileName().toString()).collect(Collectors.toList()))
                .noneMatch(name -> name.endsWith(".tmp"));
        }
    }

    private static Path goldenResults() throws URISyntaxException {
        final var url = GoldenZipTest.class.getClassLoader().getResource("golden/allure-results");
        assertThat(url).as("class path folder golden/allure-results").isNotNull();
        return Path.of(url.toURI());
    }
}
