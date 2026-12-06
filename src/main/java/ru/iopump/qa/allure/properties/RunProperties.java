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
    /**
     * A run with no new file and no batch call for this time is completed, in minutes. The reference is the time of
     * the last change of the run ({@code updated_at}), so a batch call keeps a run alive. The number of open runs is
     * limited by {@link #maxOpenRuns}.
     */
    private int idleTimeoutMinutes = 60;
    /**
     * A COMPLETING run is retried when it has been COMPLETING for this time, in minutes. It must be longer than the
     * longest generation.
     */
    private int completingRetryMinutes = 30;
    /** Time between two idle sweeps, in seconds. */
    private int idleSweepIntervalSeconds = 60;
    /** A run is compacted when it has more segments than this number. */
    private int compactAfterSegments = 256;
    /** Number of threads that make the final reports and compact runs. */
    private int completionThreads = 2;
    /** Largest wait of {@code complete?waitSeconds=}, in seconds. */
    private int maxWaitSeconds = 120;
    /** A FAILED run keeps its files for this time, in days. Then it is EXPIRED and its files are deleted. */
    private int keepFailedDays = 7;
    /** The files of a COMPLETED run are kept for this time after the completion, in days. */
    private int keepFilesAfterCompleteDays = 7;
    /** The row of a COMPLETED, ABORTED or EXPIRED run is deleted after this time without change, in days. */
    private int rowRetentionDays = 90;
    /** Time between two retention sweeps, in minutes. */
    private int retentionIntervalMinutes = 60;
}
