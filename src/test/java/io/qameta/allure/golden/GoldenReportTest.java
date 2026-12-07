package io.qameta.allure.golden;

import io.qameta.allure.ConfigurationBuilder;
import io.qameta.allure.ReportGenerator;
import io.qameta.allure.core.Configuration;
import io.qameta.allure.core.Plugin;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.iopump.qa.allure.helper.plugin.AllurePluginLoader;

import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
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
    private static final List<String> PLUGINS = GoldenSupport.PLUGINS;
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
        GoldenSupport.copyPlugins(plugins);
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

    /**
     * The web app of the fork has the Monnett Reporting look (allure-generator/src/main/javascript), so its
     * files differ from upstream. The report must ship the files that the fork built.
     */
    @Test
    void webAssetsAreTheFilesOfTheFork() throws IOException {
        for (String asset : WEB_ASSETS) {
            try (InputStream built = GoldenReportTest.class.getResourceAsStream("/" + asset)) {
                assertThat(built).as(asset + " in the generator resources").isNotNull();
                assertThat(Files.readAllBytes(forkReport.resolve(asset))).as(asset).isEqualTo(built.readAllBytes());
            }
            assertThat(upstreamReport.resolve(asset)).as("upstream " + asset).isRegularFile();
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

    /** Runs bin/allure of the upstream command line on the results of this test. */
    private static void runUpstream(Path output) throws IOException, InterruptedException {
        GoldenSupport.runUpstream(results, output);
    }

    private static void copyDirectory(Path from, Path to) throws IOException {
        GoldenSupport.copyDirectory(from, to);
    }
}
