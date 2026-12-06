package ru.iopump.qa.allure.repo;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import ru.iopump.qa.allure.entity.RunEntity;
import ru.iopump.qa.allure.entity.RunStatus;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Runs. The counters and the status change only with the atomic native updates below. Each update is
 * one short transaction.
 */
@Repository
public interface RunRepository extends JpaRepository<RunEntity, UUID> {

    Optional<RunEntity> findByPathAndExternalId(String path, String externalId);

    /**
     * Reads only the status, from the database. It never returns a cached entity of the persistence context, so
     * it sees an abort that another request committed.
     */
    @Query("select r.status from RunEntity r where r.id = :id")
    Optional<RunStatus> findStatusById(@Param("id") UUID id);

    long countByStatusIn(Collection<RunStatus> statuses);

    /** Newest first. Each filter is optional. */
    @Query("select r from RunEntity r where (:path is null or r.path = :path) "
        + "and (:externalId is null or r.externalId = :externalId) "
        + "and (:status is null or r.status = :status) order by r.createdAt desc")
    List<RunEntity> search(@Param("path") String path, @Param("externalId") String externalId,
                           @Param("status") RunStatus status, Pageable pageable);

    /** Sum of the stored bytes of the runs that take files. Null is 0. */
    @Query("select coalesce(sum(r.byteCount), 0) from RunEntity r where r.status in :statuses")
    long sumBytes(@Param("statuses") Collection<RunStatus> statuses);

    /**
     * Adds the counters of one push. The update refuses (returns 0) when the run does not take files, or when
     * a limit would be passed.
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(nativeQuery = true, value = "UPDATE app_run SET file_count = file_count + :files, "
        + "result_count = result_count + :results, byte_count = byte_count + :bytes, "
        + "last_file_at = :now, updated_at = :now "
        + "WHERE id = :id AND status IN ('OPEN','COMPLETING') "
        + "AND file_count + :files <= :maxFiles AND byte_count + :bytes <= :maxBytes")
    int addFiles(@Param("id") UUID id, @Param("files") long files, @Param("results") long results,
                 @Param("bytes") long bytes, @Param("maxFiles") long maxFiles, @Param("maxBytes") long maxBytes,
                 @Param("now") Instant now);

    /** Sets the counters to the values that were counted from the files on the disk. */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(nativeQuery = true, value = "UPDATE app_run SET file_count = :files, result_count = :results, "
        + "byte_count = :bytes WHERE id = :id AND status IN ('OPEN','COMPLETING')")
    int setCounters(@Param("id") UUID id, @Param("files") long files, @Param("results") long results,
                    @Param("bytes") long bytes);

    /** Compare and set of the status. Returns 1 when the status was one of {@code from}. */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(nativeQuery = true, value = "UPDATE app_run SET status = :to, updated_at = :now "
        + "WHERE id = :id AND status IN (:from)")
    int casStatus(@Param("id") UUID id, @Param("from") Collection<String> from, @Param("to") String to,
                  @Param("now") Instant now);
}
