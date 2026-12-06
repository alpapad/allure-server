package ru.iopump.qa.allure.helper;

import io.qameta.allure.Extension;
import io.qameta.allure.golden.GoldenSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import ru.iopump.qa.allure.helper.plugin.AllureServerPlugin;
import ru.iopump.qa.allure.properties.AllureProperties;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** The live generator has no export plugin, no listener and always stable uids. It writes one zip. */
class LiveGeneratorConfigurationTest {

    private static final String TITLE = "Live Title";

    private static LiveReportGenerator generator() {
        return new LiveReportGenerator(
            new AllureProperties(null, null, null, null, new ClassPathResource("static/icon.svg"), TITLE));
    }

    @Test
    @DisplayName("should have no jira or xray plugin, no export extension and no listener")
    void noExportAndNoListener() {
        final LiveReportGenerator generator = generator();

        assertThat(generator.plugins()).extracting(p -> p.getConfig().getId()).isNotEmpty()
            .doesNotContain("jira", "xray");
        for (Extension extension : generator.extensions()) {
            final String name = extension.getClass().getName();
            assertThat(name).doesNotStartWith("io.qameta.allure.jira").doesNotStartWith("io.qameta.allure.xray");
            assertThat(extension).isNotInstanceOf(AllureServerPlugin.class);
        }
        assertThat(generator.extensions()).anyMatch(ExecutorCiPlugin.class::isInstance);
    }

    @Test
    @DisplayName("should generate one zip with the title and stable uids, and leave no tmp file")
    void generates(@TempDir Path dir) throws IOException {
        final Path results = dir.resolve("results");
        GoldenSupport.writeResult(results, "00000000-0000-0000-0000-000000000001", "h-1", "passed", null,
            1_700_000_000_000L, 1_700_000_000_010L);
        final Path zip = dir.resolve("live/v1.zip");
        final LiveReportGenerator generator = generator();

        final Path first = generator.generate(zip, List.of(results));

        assertThat(first).isEqualTo(zip);
        assertThat(zip).isRegularFile();
        assertThat(zip.resolveSibling("v1.zip.tmp")).doesNotExist();
        assertThat(GoldenSupport.readZipEntry(zip, "index.html")).contains("<title>" + TITLE + "</title>");
        assertThat(GoldenSupport.readZipEntry(zip, "widgets/summary.json")).contains("\"reportName\":\"" + TITLE + "\"");

        // A second call makes the same test uid (stable uids are on, also when allure.reports.stable-uids is off).
        final Path second = generator.generate(dir.resolve("live/v2.zip"), List.of(results));
        assertThat(testCaseNames(first)).isEqualTo(testCaseNames(second)).hasSize(1);
        try (Stream<Path> files = Files.list(zip.getParent())) {
            assertThat(files.map(p -> p.getFileName().toString())).containsExactlyInAnyOrder("v1.zip", "v2.zip");
        }
    }

    @Test
    @DisplayName("should add data/live-run.json and the banner plugin to a live zip, and keep the banner out of a final report")
    void bannerOnlyInLive(@TempDir Path dir) throws IOException {
        final Path results = dir.resolve("results");
        GoldenSupport.writeResult(results, "00000000-0000-0000-0000-000000000002", "h-2", "passed", null,
            1_700_000_000_000L, 1_700_000_000_010L);
        final Path zip = dir.resolve("live/v3.zip");
        final byte[] json = "{\"version\":3,\"results\":1}".getBytes(java.nio.charset.StandardCharsets.UTF_8);

        generator().generate(zip, List.of(results), java.util.Map.of("data/live-run.json", json));

        assertThat(GoldenSupport.readZipEntry(zip, "data/live-run.json")).contains("\"version\":3", "\"results\":1");
        assertThat(GoldenSupport.readZipEntry(zip, "plugin/live-run/index.js")).contains("live-run.json");
        assertThat(AllureReportGenerator.loadPlugins(null, true)).extracting(p -> p.getConfig().getId())
            .contains("live-run");
        assertThat(AllureReportGenerator.loadPlugins(null)).extracting(p -> p.getConfig().getId())
            .doesNotContain("live-run");
    }

    private static List<String> testCaseNames(Path zip) throws IOException {
        try (java.util.zip.ZipFile file = new java.util.zip.ZipFile(zip.toFile())) {
            return java.util.Collections.list(file.entries()).stream().map(java.util.zip.ZipEntry::getName)
                .filter(n -> n.startsWith("data/test-cases/")).sorted().toList();
        }
    }
}
