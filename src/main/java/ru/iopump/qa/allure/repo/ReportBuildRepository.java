package ru.iopump.qa.allure.repo;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import ru.iopump.qa.allure.entity.ReportBuildEntity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface ReportBuildRepository extends JpaRepository<ReportBuildEntity, UUID> {

    @Query("select max(b.buildOrder) from ReportBuildEntity b where b.path = :path")
    Optional<Long> maxBuildOrder(@Param("path") String path);

    List<ReportBuildEntity> findTop20ByPathOrderByBuildOrderDesc(String path);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from ReportBuildEntity b where b.path = :path and b.buildOrder <= :buildOrder")
    int deleteByPathAndBuildOrderLessThanEqual(@Param("path") String path, @Param("buildOrder") long buildOrder);
}
