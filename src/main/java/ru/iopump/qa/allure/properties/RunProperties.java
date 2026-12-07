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

    /** Settings of the live render of an open run ({@code allure.run.live.*}). */
    private Live live = new Live();

    /**
     * Settings of the live render. A render starts only when a viewer asks (or in the keep-warm mode), so an
     * unseen run costs nothing. All values must be 1 or more.
     */
    @Getter
    @Setter
    @ToString
    public static class Live {
        /** The shortest time between the starts of two renders of one run, in seconds. */
        private int minIntervalSeconds = 30;
        /** The interval is at least this number times the time of the last render. */
        private int adaptiveFactor = 3;
        /** A viewer counts as present for this time after the last look, in seconds. */
        private int viewerWindowSeconds = 120;
        /** Largest number of live renders at the same time, over all runs. */
        private int maxConcurrent = 1;
        /** When true, the server renders a viewed run again also when nobody asks. Off by default. */
        private boolean keepWarm = false;
        /** The keep-warm mode renders a run for this time after the last look, in minutes. */
        private int keepWarmWindowMinutes = 5;
        /** Time between two keep-warm checks, in seconds. */
        private int keepWarmIntervalSeconds = 30;
        /** Number of live versions that stay on the disk for each run. */
        private int keepVersions = 2;
        /**
         * A live version is deleted only when it is not among the newest {@code keep-versions} and it is older than
         * this time, in minutes. A viewer that stays on an older version keeps its report.
         */
        private int keepMinutes = 15;
        /**
         * How a live version holds the attachments: {@code incremental} (the default; none is copied, they are
         * served from the run storage) or {@code full} (each attachment is copied into the version zip).
         */
        private LiveMode mode = LiveMode.INCREMENTAL;

        /** Fails with a clear message when a value is not valid. */
        public void validate() {
            require("min-interval-seconds", minIntervalSeconds);
            require("adaptive-factor", adaptiveFactor);
            require("viewer-window-seconds", viewerWindowSeconds);
            require("max-concurrent", maxConcurrent);
            require("keep-warm-window-minutes", keepWarmWindowMinutes);
            require("keep-warm-interval-seconds", keepWarmIntervalSeconds);
            require("keep-versions", keepVersions);
            require("keep-minutes", keepMinutes);
        }

        private static void require(String name, int value) {
            if (value < 1) {
                throw new IllegalArgumentException("allure.run.live." + name + " must be 1 or more, but it is " + value);
            }
        }
    }
}
