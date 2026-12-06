package ru.iopump.qa.allure.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

/**
 * One trend point of a path: the result of one server generation. There is no foreign key to
 * {@link ReportEntity}, so the row stays when the report is deleted.
 */
@Entity
@Table(name = "report_build")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ReportBuildEntity {

    @Id
    @Column(name = "report_uuid")
    private UUID reportUuid;
    @Column(name = "path", nullable = false, length = 255)
    private String path;
    /** Server sequence of the path. It is the sort key. */
    @Column(name = "build_order", nullable = false)
    private long buildOrder;
    /** The {@code buildOrder} of the {@code executor.json} of the client. It can be null. */
    @Column(name = "executor_build_order")
    private Long executorBuildOrder;
    @Column(name = "report_name", length = 255)
    private String reportName;
    @Column(name = "executor_name", length = 255)
    private String executorName;
    @Column(name = "executor_type", length = 255)
    private String executorType;
    @Column(name = "build_name", length = 255)
    private String buildName;
    @Column(name = "build_url", length = 1024)
    private String buildUrl;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
    @Column(name = "stat_failed", nullable = false)
    private int statFailed;
    @Column(name = "stat_broken", nullable = false)
    private int statBroken;
    @Column(name = "stat_skipped", nullable = false)
    private int statSkipped;
    @Column(name = "stat_passed", nullable = false)
    private int statPassed;
    @Column(name = "stat_unknown", nullable = false)
    private int statUnknown;
    @Column(name = "stat_total", nullable = false)
    private int statTotal;
    @Column(name = "duration_ms", nullable = false)
    private long durationMs;
    @Column(name = "retry_run", nullable = false)
    private int retryRun;
    @Column(name = "retry_retry", nullable = false)
    private int retryRetry;
}
