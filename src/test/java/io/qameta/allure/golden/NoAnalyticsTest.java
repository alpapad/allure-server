package io.qameta.allure.golden;

import io.qameta.allure.ConfigurationBuilder;
import io.qameta.allure.ReportGenerator;
import io.qameta.allure.core.Configuration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The fork has no Google Analytics, mail, InfluxDB or Prometheus code (task W02). The test makes no
 * network call. No Spring context.
 */
class NoAnalyticsTest {

    private static final List<String> REMOVED_CLASSES = List.of(
        "io.qameta.allure.ga.GaPlugin",
        "io.qameta.allure.mail.MailPlugin",
        "io.qameta.allure.influxdb.InfluxDbExportPlugin",
        "io.qameta.allure.prometheus.PrometheusExportPlugin");
    private static final List<String> REMOVED_PACKAGES = List.of(
        "io.qameta.allure.ga.", "io.qameta.allure.mail.", "io.qameta.allure.influxdb.",
        "io.qameta.allure.prometheus.");

    @Test
    void removedPluginClassesAreNotOnTheClassPath() {
        for (String className : REMOVED_CLASSES) {
            assertThatThrownBy(() -> Class.forName(className)).as(className)
                .isInstanceOf(ClassNotFoundException.class);
        }
    }

    @Test
    void bundledConfigurationHasNoRemovedExtension() {
        final Configuration configuration = ConfigurationBuilder.bundled().build();

        assertThat(configuration.getExtensions()).isNotEmpty()
            .noneMatch(extension -> REMOVED_PACKAGES.stream()
                .anyMatch(prefix -> extension.getClass().getName().startsWith(prefix)));
    }

    @Test
    void generatedReportHasNoAnalytics(@TempDir Path work) throws IOException, URISyntaxException {
        final Path report = work.resolve("report");
        final Path results = Path.of(getClass().getClassLoader().getResource("golden/allure-results").toURI());

        new ReportGenerator(ConfigurationBuilder.bundled().build()).generate(report, results);

        final String index = Files.readString(report.resolve("index.html"), StandardCharsets.UTF_8);
        assertThat(index).doesNotContain("googletagmanager").doesNotContain("gtag(");
        assertThat(report.resolve("export/mail.html")).doesNotExist();
        assertThat(report.resolve("export/influxDbData.txt")).doesNotExist();
        assertThat(report.resolve("export/prometheusData.txt")).doesNotExist();
    }
}
