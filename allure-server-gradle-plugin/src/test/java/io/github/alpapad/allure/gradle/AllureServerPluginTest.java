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
            assertTrue(server.openBodies().get(0).contains("\"live\":true"), server.openBodies().toString());
            final List<String> requests = server.requests();
            assertTrue(requests.indexOf("POST /api/run/r1/batches/0/done") > requests.indexOf("POST /api/run/r1/files"),
                requests.toString());
        }
    }

    @Test
    void onlySelectedTestTasksAreHandled() throws IOException {
        try (FakeServer server = new FakeServer()) {
            // The testTasks line is in the allureServer block, which comes after the plugin is applied.
            writeBuild(server.url(), "  testTasks = ['journeyCheck']\n");
            Files.writeString(project.resolve("build.gradle"), "tasks.register('journeyCheck', Test) {\n"
                + "  useJUnitPlatform()\n  testClassesDirs = sourceSets.test.output.classesDirs\n"
                + "  classpath = sourceSets.test.runtimeClasspath\n}\n"
                + "gradle.taskGraph.whenReady {\n"
                + "  ['test', 'journeyCheck'].each { name ->\n"
                + "    def t = tasks.getByName(name)\n"
                + "    println 'CHECK ' + name + ' finalizers=' + t.finalizedBy.getDependencies(t)*.name\n"
                + "    println 'CHECK ' + name + ' args=' + t.jvmArgumentProviders.collectMany { it.asArguments().toList() }"
                + ".findAll { it.startsWith('-Dallure.server.url') || it.startsWith('-Dallure.server.live') }.size()\n"
                + "  }\n}\n", java.nio.file.StandardOpenOption.APPEND);

            final BuildResult result = runner("test", "journeyCheck", "--dry-run").build();

            final String out = result.getOutput();
            assertTrue(out.contains("CHECK journeyCheck finalizers=[allureBatchDone]"), out);
            assertTrue(out.contains("CHECK journeyCheck args=2"), out);
            assertTrue(out.contains("CHECK test finalizers=[]"), out);
            assertTrue(out.contains("CHECK test args=0"), out);
        }
    }

    private GradleRunner runner(final String... arguments) {
        return GradleRunner.create().withProjectDir(project.toFile()).withPluginClasspath().withArguments(arguments);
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
