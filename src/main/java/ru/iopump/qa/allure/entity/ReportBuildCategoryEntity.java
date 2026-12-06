package ru.iopump.qa.allure.entity;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Number of test results of one category in one build (point of the categories trend). */
@Entity
@Table(name = "report_build_category")
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ReportBuildCategoryEntity {

    @EmbeddedId
    private ReportBuildCategoryId id;
    @Column(name = "count", nullable = false)
    private int count;
}
