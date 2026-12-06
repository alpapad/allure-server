package ru.iopump.qa.allure.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.io.Serial;
import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

/**
 * One batch of a run (a CI step or a shard that pushes files). The status changes only with the atomic native
 * updates of {@code RunBatchRepository}, not with this entity.
 */
@Entity
@Table(name = "app_run_batch")
@IdClass(RunBatchEntity.Key.class)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@EqualsAndHashCode(of = {"runId", "batchId"})
public class RunBatchEntity {

    @Id
    @Column(name = "run_id", nullable = false)
    private UUID runId;

    @Id
    @Column(name = "batch_id", nullable = false, length = 64)
    private String batchId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 16)
    private RunBatchStatus status;

    @Column(name = "file_count", nullable = false)
    private long fileCount;

    @Column(name = "byte_count", nullable = false)
    private long byteCount;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "done_at")
    private Instant doneAt;

    /** The primary key of a batch. */
    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @EqualsAndHashCode
    public static class Key implements Serializable {
        @Serial
        private static final long serialVersionUID = 1L;

        private UUID runId;
        private String batchId;
    }
}
