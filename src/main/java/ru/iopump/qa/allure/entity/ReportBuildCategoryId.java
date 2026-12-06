package ru.iopump.qa.allure.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.UUID;

/** Key of {@link ReportBuildCategoryEntity}. */
@Embeddable
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ReportBuildCategoryId implements Serializable {

    private static final long serialVersionUID = 1L;

    @Column(name = "report_uuid", nullable = false)
    private UUID reportUuid;
    @Column(name = "name", nullable = false, length = 255)
    private String name;
}
