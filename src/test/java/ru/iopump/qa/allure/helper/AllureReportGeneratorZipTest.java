package ru.iopump.qa.allure.helper;

import io.qameta.allure.core.LaunchResults;
import io.qameta.allure.golden.GoldenSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import ru.iopump.qa.allure.helper.plugin.AllureServerPlugin;
import ru.iopump.qa.allure.properties.AllureProperties;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipFile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

/** The real {@link AllureReportGenerator} writes one zip with the branding, the title and the logo inside. */
class AllureReportGeneratorZipTest {

    private static final String TITLE = "My Zip Title";

    @Test
    void zipHasTheBrandTheTitleAndTheLogo(@TempDir Path dir) throws IOException {
        final Recorder recorder = new Recorder();
        final AllureReportGenerator generator = generator(recorder);
        final Path zip = dir.resolve("reports/abc.zip");

        final Path returned = generator.generate(zip, List.of(results(dir)), "http://localhost/reports/abc/");

        assertThat(returned).isEqualTo(zip);
        assertThat(zip).isRegularFile();
        assertThat(zip.resolveSibling("abc.zip.tmp")).doesNotExist();
        assertThat(zip.resolveSibling("abc")).doesNotExist();
        try (ZipFile file = new ZipFile(zip.toFile())) {
            for (String name : List.of("plugin/brew-brand/brew-brand.css", "plugin/brew-brand/brew-brand.js",
                "plugin/brew-brand/favicon.svg", "plugin/custom-logo/icon.svg", "plugin/custom-logo/styles.css")) {
                assertThat(file.getEntry(name)).as(name).isNotNull();
            }
        }
        final String index = GoldenSupport.readZipEntry(zip, "index.html");
        assertThat(index).contains("<title>" + TITLE + "</title>");
        final int logoCss = index.indexOf("plugin/custom-logo/styles.css");
        final int brandCss = index.indexOf("plugin/brew-brand/brew-brand.css");
        assertThat(logoCss).isPositive();
        assertThat(brandCss).as("brand css after the logo css").isGreaterThan(logoCss);
        assertThat(index).contains("plugin/brew-brand/brew-brand.js");
        assertThat(GoldenSupport.readZipEntry(zip, "widgets/summary.json")).contains("\"reportName\":\"" + TITLE + "\"");
        assertThat(GoldenSupport.readZipEntry(zip, "plugin/custom-logo/styles.css")).contains("url('icon.svg')");
        assertThat(recorder.finishPath).isEqualTo(dir.resolve("reports/abc"));
        assertThat(recorder.finishPath).doesNotExist();
    }

    @Test
    void aFailingGenerationLeavesNeitherZipNorTmp(@TempDir Path dir) throws IOException {
        final Path results = results(dir);
        // an attachment that cannot be read: the copy fails in the middle of the generation
        final Path secret = Files.writeString(results.resolve("secret-attachment.txt"), "secret");
        Files.writeString(results.resolve("secret-result.json"), """
            {"uuid":"s-1","historyId":"s-h","fullName":"x.s","name":"s","status":"passed","stage":"finished",
            "start":1700000000020,"stop":1700000000030,
            "attachments":[{"name":"secret","source":"secret-attachment.txt","type":"text/plain"}]}""");
        Files.setPosixFilePermissions(secret, java.util.Set.of());
        assumeFalse(Files.isReadable(secret), "the user can read a file without permissions (root)");
        final Path zip = dir.resolve("reports/failing.zip");

        try {
            assertThatThrownBy(() -> generator(new Recorder()).generate(zip, List.of(results), "http://localhost/"))
                .isInstanceOf(RuntimeException.class);
        } finally {
            Files.setPosixFilePermissions(secret, java.nio.file.attribute.PosixFilePermissions.fromString("rw-r--r--"));
        }

        assertThat(zip).doesNotExist();
        try (Stream<Path> files = Files.list(zip.getParent())) {
            assertThat(files.toList()).isEmpty();
        }
    }

    private static AllureReportGenerator generator(AllureServerPlugin listener) {
        return new AllureReportGenerator(List.of(listener), properties(), null, null);
    }

    private static AllureProperties properties() {
        return new AllureProperties(null, null, null, null, new ClassPathResource("static/icon.svg"), TITLE);
    }

    private static Path results(Path dir) throws IOException {
        final Path results = dir.resolve("results");
        GoldenSupport.writeResult(results, "00000000-0000-0000-0000-000000000001", "h-1", "passed", null,
            1_700_000_000_000L, 1_700_000_000_010L);
        return results;
    }

    /** A listener that records the path of the generation. */
    private static class Recorder implements AllureServerPlugin {
        private Path finishPath;
        private final List<String> calls = new ArrayList<>();

        @Override
        public void onGenerationStart(Collection<Path> resultsDirectories, Context context) {
            calls.add("start");
        }

        @Override
        public void onGenerationFinish(Path reportDirectory, Collection<LaunchResults> launchResults, Context context) {
            finishPath = reportDirectory;
            calls.add("finish");
        }

        @Override
        public String getName() {
            return "recorder";
        }
    }
}
