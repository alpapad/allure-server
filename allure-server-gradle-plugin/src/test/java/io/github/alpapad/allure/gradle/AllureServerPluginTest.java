package io.github.alpapad.allure.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.BuildTask;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AllureServerPluginTest {

    @TempDir
    Path project;

    @Test
    void batchDoneRunsAfterFailedTest() throws IOException {
        try (FakeServer server = new FakeServer()) {
            writeBuild(server.url(), "");
            final Path test = project.resolve("src/test/java/FailTest.java");
            Files.createDirectories(test.getParent());
            Files.writeString(test, "import org.junit.jupiter.api.Test;\n"
                + "class FailTest { @Test void fails() { throw new AssertionError(\"expected\"); } }\n");

            final BuildResult result = runner("test").buildAndFail();

            assertEquals(TaskOutcome.FAILED, result.task(":test").getOutcome());
            assertEquals(TaskOutcome.SUCCESS, result.task(":allureBatchDone").getOutcome());
            final List<String> order = result.getTasks().stream().map(BuildTask::getPath).toList();
            assertTrue(order.indexOf(":allureBatchDone") > order.indexOf(":test"), order.toString());
            assertTrue(server.requests().contains("POST /api/run/r1/batches/0/done"), server.requests().toString());
        }
    }

    @Test
    void syncUploadsMissingFiles() throws IOException {
        try (FakeServer server = new FakeServer()) {
            writeBuild(server.url(), "");
            final Path results = project.resolve("build/allure-results");
            Files.createDirectories(results);
            for (String name : List.of("a-result.json", "b-result.json", "x-attachment.txt",
                "environment.properties", "executor.json")) {
                Files.writeString(results.resolve(name), "content of " + name);
            }
            final Path a = results.resolve("a-result.json");
            Files.writeString(results.resolve(".allure-server-uploaded-1"),
                "a-result.json\t" + Files.size(a) + "\t" + Files.getLastModifiedTime(a).toMillis() + "\n");

            final BuildResult result = runner("allureBatchDone").build();

            assertEquals(TaskOutcome.SUCCESS, result.task(":allureBatchDone").getOutcome());
            assertEquals(Set.of("b-result.json", "x-attachment.txt", "environment.properties"),
                Set.copyOf(server.zipEntries()));
            assertEquals(3, server.zipEntries().size());
            final List<String> requests = server.requests();
            assertTrue(requests.indexOf("POST /api/run/r1/batches/0/done") > requests.indexOf("POST /api/run/r1/files"),
                requests.toString());
        }
    }

    private GradleRunner runner(final String task) {
        return GradleRunner.create().withProjectDir(project.toFile()).withPluginClasspath().withArguments(task);
    }

    private void writeBuild(final String url, final String extra) throws IOException {
        Files.writeString(project.resolve("settings.gradle"), "");
        final String jars = System.getProperty("junit.classpath").replace("\\", "/");
        final String files = String.join(", ", java.util.Arrays.stream(jars.split(java.io.File.pathSeparator))
            .map(p -> "'" + p + "'").toList());
        Files.writeString(project.resolve("build.gradle"), "plugins {\n  id 'java'\n  id 'io.github.alpapad.allure-server'\n}\n"
            + "allureServer {\n  serverUrl = '" + url + "'\n  token = 'secret'\n  reportPath = ['e2e']\n"
            + "  externalId = '1'\n  addClient = false\n" + extra + "}\n"
            + "dependencies {\n  testImplementation files(" + files + ")\n}\n"
            + "test { useJUnitPlatform() }\n");
    }
}
