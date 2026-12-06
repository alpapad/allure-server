package ru.iopump.qa.allure.properties;

import lombok.Getter;
import lombok.Setter;
import lombok.ToString;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;

/**
 * Settings of the run API ({@code allure.run.*}). A value of 0 for a limit means "no limit" only where the
 * field says it.
 */
@ConfigurationProperties(prefix = "allure.run")
@Getter
@Setter
@ToString
public class RunProperties {

    /** Folder of the run files. One sub folder for each run. */
    private Path dir = Path.of("allure/runs/");
    /** Folder for the temporary copies of a push. The multipart upload uses the same folder. */
    private Path tmpDir = Path.of("allure/tmp/");
    /** Largest file of a push, in bytes. */
    private long maxFileBytes = 100L * 1024 * 1024;
    /** Largest number of different file names of one run. */
    private long maxFiles = 500_000;
    /** Largest number of stored bytes of one run. */
    private long maxBytes = 20L * 1024 * 1024 * 1024;
    /** Largest number of runs with the status OPEN or COMPLETING. */
    private int maxOpenRuns = 20;
    /** Largest number of stored bytes of all open runs together. 0 means no limit. */
    private long maxTotalBytes = 0;
    /** Free disk space that must stay after a write, in bytes. */
    private long minFreeBytes = 1024L * 1024 * 1024;
    /** Largest number of segments (pushes) of one run. W08 removes this limit when it adds the compaction. */
    private int maxSegments = 20_000;
}
