package ru.iopump.qa.allure.repo;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import ru.iopump.qa.allure.entity.TestHistoryEntity;

import java.util.List;

@Repository
public interface TestHistoryRepository extends JpaRepository<TestHistoryEntity, Long> {

    /**
     * The newest {@code depth} rows of each {@code history_id} of a path. Plain SQL that H2 (PostgreSQL mode)
     * and PostgreSQL both run. Order: {@code history_id}, then newest first.
     */
    @Query(value = "select x.id, x.path, x.history_id, x.report_uuid, x.build_order, x.test_uid, x.status, "
        + "x.status_details, x.start_ms, x.stop_ms, x.duration_ms from ("
        + "select t.*, row_number() over (partition by t.history_id order by t.build_order desc) as rn "
        + "from test_history t where t.path = :path) x "
        + "where x.rn <= :depth order by x.history_id, x.build_order desc", nativeQuery = true)
    List<TestHistoryEntity> findNewestPerHistoryId(@Param("path") String path, @Param("depth") int depth);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from TestHistoryEntity t where t.path = :path and t.buildOrder <= :buildOrder")
    int deleteByPathAndBuildOrderLessThanEqual(@Param("path") String path, @Param("buildOrder") long buildOrder);
}
