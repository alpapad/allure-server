package ru.iopump.qa.allure.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

/**
 * One result of one test (one {@code history_id}) in one build. The row holds the report uuid and the test
 * uid, never a link. The link is made when the history is written for a new generation.
 */
@Entity
@Table(name = "test_history")
@Data
@NoArgsConstructor
@AllArgsConstructor
public class TestHistoryEntity {

    /** Maximum length of the status details. It is the length of the column. */
    public static final int MAX_STATUS_DETAILS = 4000;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "path", nullable = false, length = 255)
    private String path;
    @Column(name = "history_id", nullable = false, length = 255)
    private String historyId;
    @Column(name = "report_uuid", nullable = false)
    private UUID reportUuid;
    @Column(name = "build_order", nullable = false)
    private long buildOrder;
    @Column(name = "test_uid", nullable = false, length = 64)
    private String testUid;
    @Column(name = "status", length = 16)
    private String status;
    @Column(name = "status_details", length = MAX_STATUS_DETAILS)
    private String statusDetails;
    @Column(name = "start_ms")
    private Long startMs;
    @Column(name = "stop_ms")
    private Long stopMs;
    @Column(name = "duration_ms")
    private Long durationMs;

    /** Makes a new row. The status details are cut to {@value #MAX_STATUS_DETAILS} characters. */
    public static TestHistoryEntity of(String path, String historyId, UUID reportUuid, long buildOrder, String testUid,
                                       String status, String statusDetails, Long startMs, Long stopMs, Long durationMs) {
        final String details = statusDetails != null && statusDetails.length() > MAX_STATUS_DETAILS
            ? statusDetails.substring(0, MAX_STATUS_DETAILS)
            : statusDetails;
        return new TestHistoryEntity(null, path, historyId, reportUuid, buildOrder, testUid, status, details,
            startMs, stopMs, durationMs);
    }
}
