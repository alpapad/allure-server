package io.qameta.allure.golden;

import io.qameta.allure.ConfigurationBuilder;
import io.qameta.allure.ReportGenerator;
import io.qameta.allure.core.Configuration;
import io.qameta.allure.core.Plugin;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.iopump.qa.allure.helper.AllureReportGenerator;
import ru.iopump.qa.allure.helper.plugin.AllurePluginLoader;

import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Golden test: the vendored generator (fork) and upstream Allure 2.39.0 make the same report from the same
 * results, with the same plugins. The fork runs in the test JVM. Upstream runs as a separate process
 * (the command line from the Gradle configuration {@code upstreamAllureCli}), because the two have the same
 * package names and cannot be in one JVM. No Spring context.
 */
class GoldenReportTest {

    /** The plugins in the {@code allure.yml} of the upstream command line. */
    private static final List<String> PLUGINS = List.of(
        "junit-xml-plugin", "xunit-xml-plugin", "trx-plugin", "behaviors-plugin", "packages-plugin",
        "screen-diff-plugin", "xctest-plugin", "jira-plugin", "xray-plugin");
    private static final List<String> WEB_ASSETS = List.of("app.js", "styles.css", "favicon.ico");

    @TempDir
    static Path work;

    private static Path results;
    private static Path forkReport;
    private static Path upstreamReport;
    private static final GoldenReportNormalizer NORMALIZER = new GoldenReportNormalizer();

    @BeforeAll
    static void generateBothReports() throws Exception {
        results = work.resolve("results");
        copyDirectory(goldenResults(), results);

        final Path plugins = work.resolve("plugins");
        copyPlugins(plugins);
        forkReport = work.resolve("fork");
        final AllurePluginLoader loader = new AllurePluginLoader(GoldenReportTest.class.getClassLoader());
        final List<Plugin> loaded;
        try (Stream<Path> folders = Files.list(plugins)) {
            loaded = folders.sorted().map(loader::loadPlugin).flatMap(Optional::stream).collect(Collectors.toList());
        }
        assertThat(loaded).as("plugins of the fork").hasSize(PLUGINS.size());
        final Configuration configuration = ConfigurationBuilder.bundled().withPlugins(loaded).build();
        new ReportGenerator(configuration).generate(forkReport, results);

        upstreamReport = work.resolve("upstream");
        runUpstream(upstreamReport);
    }

    @Test
    void dataIsTheSame() throws IOException {
        final GoldenReportNormalizer.Result result = NORMALIZER.compare(upstreamReport, forkReport);
        System.out.println("Golden test, files that needed normalization: " + result.normalizedFiles());
        assertThat(result.differences().stream().filter(difference -> !difference.contains("widgets/")))
            .as(result.describe()).isEmpty();
    }

    @Test
    void widgetsAreTheSame() throws IOException {
        final GoldenReportNormalizer.Result result = NORMALIZER.compare(upstreamReport, forkReport);
        assertThat(result.differences().stream().filter(difference -> difference.contains("widgets/")))
            .as(result.describe()).isEmpty();
        try (Stream<Path> widgets = Files.list(forkReport.resolve("widgets"))) {
            assertThat(widgets.count()).as("widget files").isPositive();
        }
    }

    @Test
    void webAssetsAreEqualByteForByte() throws IOException {
        for (String asset : WEB_ASSETS) {
            assertThat(Files.readAllBytes(forkReport.resolve(asset)))
                .as(asset).isEqualTo(Files.readAllBytes(upstreamReport.resolve(asset)));
        }
    }

    @Test
    void reportIsNotEmpty() throws IOException {
        try (Stream<Path> testCases = Files.list(forkReport.resolve("data/test-cases"))) {
            assertThat(testCases.count()).as("test cases in the fork report").isPositive();
        }
        try (Stream<Path> testCases = Files.list(upstreamReport.resolve("data/test-cases"))) {
            assertThat(testCases.count()).as("test cases in the upstream report").isPositive();
        }
    }

    @Test
    void upstreamRan() {
        assertThat(upstreamReport.resolve("index.html")).isRegularFile();
    }

    @Test
    void twoRunsOfUpstreamAreTheSame(@TempDir Path second) throws Exception {
        runUpstream(second.resolve("again"));

        final GoldenReportNormalizer.Result result = NORMALIZER.compare(upstreamReport, second.resolve("again"));

        assertThat(result.differences()).as(result.describe()).isEmpty();
    }

    @Test
    void aChangedValueIsFound(@TempDir Path changed) throws IOException {
        copyDirectory(forkReport, changed);
        final Path widget = changed.resolve("widgets/summary.json");
        final String content = Files.readString(widget, StandardCharsets.UTF_8);
        assertThat(content).contains("\"passed\":3");
        Files.writeString(widget, content.replace("\"passed\":3", "\"passed\":4"), StandardCharsets.UTF_8);

        final GoldenReportNormalizer.Result result = NORMALIZER.compare(upstreamReport, changed);

        assertThat(result.differences()).anyMatch(difference -> difference.contains("widgets/summary.json"));
    }

    @Test
    void anAddedFileIsFound(@TempDir Path changed) throws IOException {
        copyDirectory(forkReport, changed);
        Files.writeString(changed.resolve("data/extra.json"), "{}", StandardCharsets.UTF_8);

        final GoldenReportNormalizer.Result result = NORMALIZER.compare(upstreamReport, changed);

        assertThat(result.differences()).contains("only in fork: data/extra.json");
    }

    ///// helpers /////

    private static Path goldenResults() throws URISyntaxException {
        final var url = GoldenReportTest.class.getClassLoader().getResource("golden/allure-results");
        assertThat(url).as("class path folder golden/allure-results").isNotNull();
        return Path.of(url.toURI());
    }

    /** Copies the nine plugin folders from the class path, with the file list that the build writes. */
    private static void copyPlugins(Path target) throws IOException {
        final ClassLoader classLoader = GoldenReportTest.class.getClassLoader();
        try (InputStream index = classLoader.getResourceAsStream(AllureReportGenerator.PLUGIN_INDEX)) {
            assertThat(index).as(AllureReportGenerator.PLUGIN_INDEX).isNotNull();
            final List<String> files = new String(index.readAllBytes(), StandardCharsets.UTF_8).lines()
                .map(String::strip)
                .filter(file -> PLUGINS.contains(file.substring(0, Math.max(0, file.indexOf('/')))))
                .collect(Collectors.toList());
            for (String file : files) {
                try (InputStream in = classLoader.getResourceAsStream("plugins/" + file)) {
                    assertThat(in).as("plugins/" + file).isNotNull();
                    final Path to = target.resolve(file);
                    Files.createDirectories(to.getParent());
                    Files.copy(in, to);
                }
            }
        }
    }

    /** Runs bin/allure of the upstream command line. Only this script of the unpacked tool runs. */
    private static void runUpstream(Path output) throws IOException, InterruptedException {
        final String home = System.getProperty("allure.golden.upstream.home");
        assertThat(home).as("system property allure.golden.upstream.home (set by Gradle)").isNotBlank();
        final Path script = Path.of(home, "bin", "allure");
        assertThat(script).as("upstream command line").isRegularFile();

        final ProcessBuilder builder = new ProcessBuilder(script.toString(), "generate", results.toString(),
            "-o", output.toString(), "--clean");
        builder.environment().put("JAVA_HOME", System.getProperty("java.home"));
        builder.redirectErrorStream(true);
        final Path log = Files.createTempFile("golden-upstream", ".log");
        builder.redirectOutput(log.toFile());
        final Process process = builder.start();
        if (!process.waitFor(120, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new AssertionError("Upstream allure did not end in 120 s. Output: " + Files.readString(log));
        }
        assertThat(process.exitValue()).as("exit code of upstream allure. Output: " + Files.readString(log))
            .isZero();
        Files.deleteIfExists(log);
    }

    private static void copyDirectory(Path from, Path to) throws IOException {
        try (Stream<Path> stream = Files.walk(from)) {
            for (Path source : (Iterable<Path>) stream::iterator) {
                final Path target = to.resolve(from.relativize(source).toString());
                if (Files.isDirectory(source)) {
                    Files.createDirectories(target);
                } else {
                    Files.createDirectories(target.getParent());
                    Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }
}
