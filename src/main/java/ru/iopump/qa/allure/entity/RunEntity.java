package ru.iopump.qa.allure.entity;

import jakarta.persistence.Column;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

import java.time.Instant;
import java.util.UUID;

/**
 * One run: one open report build for one report path. Many clients push result files into it.
 * The counters change only with atomic SQL updates (see {@code RunRepository}), not with this entity.
 * W07 writes only some columns. The other columns keep their defaults for W08 and W09.
 */
@Entity
@Table(name = "app_run")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@EqualsAndHashCode(of = "id")
@ToString(exclude = "executorInfo")
public class RunEntity {

    @Id
    private UUID id;

    @Version
    @Column(nullable = false)
    @Builder.Default
    private long version = 0;

    @Column(name = "path", nullable = false, length = 255)
    private String path;

    @Column(name = "external_id", nullable = false, length = 128)
    private String externalId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 16)
    private RunStatus status;

    @Column(name = "expected_batches", nullable = false)
    private int expectedBatches;

    @Column(name = "done_batches", nullable = false)
    private int doneBatches;

    @Column(name = "file_count", nullable = false)
    private long fileCount;

    @Column(name = "result_count", nullable = false)
    private long resultCount;

    @Column(name = "byte_count", nullable = false)
    private long byteCount;

    @Column(name = "live_enabled", nullable = false)
    private boolean liveEnabled;

    @Column(name = "live_version", nullable = false)
    private int liveVersion;

    @Column(name = "live_rendered_at")
    private Instant liveRenderedAt;

    /** The start of the last live render that did not publish. */
    @Column(name = "live_attempted_at")
    private Instant liveAttemptedAt;

    @Column(name = "live_viewed_at")
    private Instant liveViewedAt;

    @Column(name = "live_render_ms", nullable = false)
    private long liveRenderMs;

    /** Number of result files in the published live version. */
    @Column(name = "live_results", nullable = false)
    private long liveResults;

    @Column(name = "base_url", length = 512)
    private String baseUrl;

    /** JSON text of the executor info of the first open request. */
    @Column(name = "executor_info", length = 4000)
    private String executorInfo;

    @Column(name = "report_uuid")
    private UUID reportUuid;

    @Column(name = "report_count", nullable = false)
    private int reportCount;

    @Column(name = "pending_report_uuid")
    private UUID pendingReportUuid;

    @Column(name = "files_deleted_at")
    private Instant filesDeletedAt;

    @Column(name = "created_by", nullable = false, length = 128)
    private String createdBy;

    @Column(name = "error", length = 1024)
    private String error;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "last_file_at")
    private Instant lastFileAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "reopened_at")
    private Instant reopenedAt;
}
