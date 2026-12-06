package ru.iopump.qa.allure.entity;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class ReportEntityTest {

    @Test
    @DisplayName("should give the size of a zip file in KB, and 0 for null, a missing path and a folder")
    void sizeKB(@TempDir Path dir) throws IOException {
        final Path file = Files.write(dir.resolve("r.zip"), new byte[3 * 1024 + 10]);
        Files.write(Files.createDirectories(dir.resolve("folder")).resolve("a.bin"), new byte[10 * 1024]);

        assertThat(ReportEntity.sizeKB(file)).isEqualTo(3);
        assertThat(ReportEntity.sizeKB(null)).isZero();
        assertThat(ReportEntity.sizeKB(dir.resolve("missing.zip"))).isZero();
        assertThat(ReportEntity.sizeKB(dir.resolve("folder"))).isZero();
    }
}
