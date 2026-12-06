package ru.iopump.qa.allure.repo;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import ru.iopump.qa.allure.entity.ReportBuildCategoryEntity;
import ru.iopump.qa.allure.entity.ReportBuildCategoryId;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Repository
public interface ReportBuildCategoryRepository extends JpaRepository<ReportBuildCategoryEntity, ReportBuildCategoryId> {

    List<ReportBuildCategoryEntity> findByIdReportUuidIn(Collection<UUID> reportUuids);

    /** Deletes the category rows of the builds that {@code deleteByPathAndBuildOrderLessThanEqual} deletes. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from ReportBuildCategoryEntity c where c.id.reportUuid in "
        + "(select b.reportUuid from ReportBuildEntity b where b.path = :path and b.buildOrder <= :buildOrder)")
    int deleteByBuildPathAndBuildOrderLessThanEqual(@Param("path") String path, @Param("buildOrder") long buildOrder);
}
