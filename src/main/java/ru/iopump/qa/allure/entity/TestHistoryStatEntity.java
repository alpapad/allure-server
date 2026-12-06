package ru.iopump.qa.allure.entity;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** The statistic of one test over all builds of a path (the {@code statistic} of {@code history.json}). */
@Entity
@Table(name = "test_history_stat")
@Data
@NoArgsConstructor
@AllArgsConstructor
public class TestHistoryStatEntity {

    @EmbeddedId
    private TestHistoryStatId id;
    @Column(name = "failed", nullable = false)
    private int failed;
    @Column(name = "broken", nullable = false)
    private int broken;
    @Column(name = "skipped", nullable = false)
    private int skipped;
    @Column(name = "passed", nullable = false)
    private int passed;
    @Column(name = "unknown_count", nullable = false)
    private int unknown;
    @Column(name = "total", nullable = false)
    private int total;
}
