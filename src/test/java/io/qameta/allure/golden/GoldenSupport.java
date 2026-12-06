package io.qameta.allure.golden;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.qameta.allure.ReportGenerator;
import io.qameta.allure.core.Plugin;
import io.qameta.allure.output.DuplicatePolicy;
import io.qameta.allure.output.ZipReportOutput;
import ru.iopump.qa.allure.helper.AllureReportGenerator;
import ru.iopump.qa.allure.helper.plugin.AllurePluginLoader;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.assertj.core.api.Assertions.assertThat;

/** Helpers that the golden tests share: the plugins, the upstream command line, and small result files. */
public final class GoldenSupport {

    /** The plugins in the {@code allure.yml} of the upstream command line. */
    static final List<String> PLUGINS = List.of(
        "junit-xml-plugin", "xunit-xml-plugin", "trx-plugin", "behaviors-plugin", "packages-plugin",
        "screen-diff-plugin", "xctest-plugin", "jira-plugin", "xray-plugin");

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private GoldenSupport() {
    }

    /** Copies the nine plugin folders from the class path, with the file list that the build writes. */
    static void copyPlugins(Path target) throws IOException {
        final ClassLoader classLoader = GoldenSupport.class.getClassLoader();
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

    /** Loads the plugins that {@link #copyPlugins} copied. */
    static List<Plugin> loadPlugins(Path plugins) throws IOException {
        final AllurePluginLoader loader = new AllurePluginLoader(GoldenSupport.class.getClassLoader());
        final List<Plugin> loaded;
        try (Stream<Path> folders = Files.list(plugins)) {
            loaded = folders.sorted().map(loader::loadPlugin).flatMap(Optional::stream).collect(Collectors.toList());
        }
        assertThat(loaded).as("plugins of the fork").hasSize(PLUGINS.size());
        return loaded;
    }

    /** Runs bin/allure of the upstream command line. Only this script of the unpacked tool runs. */
    static void runUpstream(Path results, Path output) throws IOException, InterruptedException {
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

    /**
     * Generates a report with the fork into a zip file ({@link ZipReportOutput}, policy THROW), and unpacks the
     * zip into a folder for the compare.
     *
     * @return the zip file {@code <folder>.zip}
     */
    static Path generateZipAndUnpack(ReportGenerator fork, List<Path> dirs, Path folder) throws IOException {
        final Path zip = folder.resolveSibling(folder.getFileName() + ".zip");
        try (ZipReportOutput out = new ZipReportOutput(zip, DuplicatePolicy.THROW)) {
            fork.generate(out, dirs);
            out.commit();
        }
        unzip(zip, folder);
        return zip;
    }

    /** Reads one entry of a zip file as text. */
    public static String readZipEntry(Path zip, String name) throws IOException {
        try (ZipFile file = new ZipFile(zip.toFile())) {
            final ZipEntry entry = file.getEntry(name);
            assertThat(entry).as("entry " + name + " in " + zip.getFileName()).isNotNull();
            try (InputStream in = file.getInputStream(entry)) {
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
        }
    }

    /** Unpacks a zip file into a folder. */
    static void unzip(Path zip, Path folder) throws IOException {
        try (ZipFile file = new ZipFile(zip.toFile())) {
            for (ZipEntry entry : Collections.list(file.entries())) {
                final Path target = folder.resolve(entry.getName());
                assertThat(target.normalize().startsWith(folder.normalize())).as("entry " + entry.getName()).isTrue();
                Files.createDirectories(target.getParent());
                try (InputStream in = file.getInputStream(entry)) {
                    Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    static void copyDirectory(Path from, Path to) throws IOException {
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

    /**
     * Writes a small Allure result file {@code <uuid>-result.json}.
     *
     * @param dir       the results folder
     * @param uuid      the result uuid (a fixed value gives a repeatable test)
     * @param historyId the history id of the test
     * @param status    the status, for example {@code passed}
     * @param message   the status message, or null
     * @param start     start time in milliseconds
     * @param stop      stop time in milliseconds
     */
    public static void writeResult(Path dir, String uuid, String historyId, String status, String message,
                                   long start, long stop) throws IOException {
        final ObjectNode result = MAPPER.createObjectNode();
        result.put("uuid", uuid);
        result.put("historyId", historyId);
        result.put("fullName", "golden." + historyId);
        result.put("name", historyId);
        result.put("status", status);
        if (message != null) {
            result.putObject("statusDetails").put("message", message);
        }
        result.put("stage", "finished");
        result.put("start", start);
        result.put("stop", stop);
        Files.createDirectories(dir);
        Files.writeString(dir.resolve(uuid + "-result.json"), MAPPER.writeValueAsString(result), StandardCharsets.UTF_8);
    }

    /** Writes the {@code executor.json} of a client. */
    public static void writeExecutor(Path dir, long buildOrder, String reportUrl) throws IOException {
        final ObjectNode executor = MAPPER.createObjectNode();
        executor.put("name", "Golden CI");
        executor.put("type", "CI");
        executor.put("url", "http://golden/ci");
        executor.put("buildOrder", buildOrder);
        executor.put("buildName", "Build " + buildOrder);
        executor.put("buildUrl", "http://golden/ci/" + buildOrder);
        executor.put("reportName", "Build " + buildOrder);
        executor.put("reportUrl", reportUrl);
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("executor.json"), MAPPER.writeValueAsString(executor), StandardCharsets.UTF_8);
    }
}
