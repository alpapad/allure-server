package ru.iopump.qa.allure.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/** Key of {@link TestHistoryStatEntity}. */
@Embeddable
@Data
@NoArgsConstructor
@AllArgsConstructor
public class TestHistoryStatId implements Serializable {

    private static final long serialVersionUID = 1L;

    @Column(name = "path", nullable = false, length = 255)
    private String path;
    @Column(name = "history_id", nullable = false, length = 255)
    private String historyId;
}
