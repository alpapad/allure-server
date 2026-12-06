package io.qameta.allure.output;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class DirectoryReportOutputTest {

    @Test
    void writesNestedNamesAndReplacesAFile(@TempDir Path dir) throws IOException {
        final Path root = dir.resolve("report");
        try (DirectoryReportOutput out = new DirectoryReportOutput(root)) {
            out.put("data/a/b.json", "one".getBytes(StandardCharsets.UTF_8));
            out.put("data/a/b.json", "two".getBytes(StandardCharsets.UTF_8));
            final Path source = Files.writeString(dir.resolve("source.txt"), "copied");
            out.put("plugin/x/c.txt", source);
            out.commit();
        }

        assertThat(root.resolve("data/a/b.json")).hasContent("two");
        assertThat(root.resolve("plugin/x/c.txt")).hasContent("copied");
    }

    @Test
    void abortDoesNotDeleteTheRoot(@TempDir Path dir) {
        final Path root = dir.resolve("report");
        final DirectoryReportOutput out = new DirectoryReportOutput(root);
        out.put("index.html", new byte[] {1});

        out.abort();
        out.close();

        assertThat(root.resolve("index.html")).exists();
    }
}
