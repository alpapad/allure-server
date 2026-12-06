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

    /**
     * Sets the counters to the values that were counted from the files on the disk. It also works for a COMPLETED or
     * FAILED run, because a push loads the counters before it re-opens the run.
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(nativeQuery = true, value = "UPDATE app_run SET file_count = :files, result_count = :results, "
        + "byte_count = :bytes WHERE id = :id AND status IN ('OPEN','COMPLETING','COMPLETED','FAILED')")
    int setCounters(@Param("id") UUID id, @Param("files") long files, @Param("results") long results,
                    @Param("bytes") long bytes);

    /** Compare and set of the status. Returns 1 when the status was one of {@code from}. */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(nativeQuery = true, value = "UPDATE app_run SET status = :to, updated_at = :now "
        + "WHERE id = :id AND status IN (:from)")
    int casStatus(@Param("id") UUID id, @Param("from") Collection<String> from, @Param("to") String to,
                  @Param("now") Instant now);

    /** Sets the number of done batches to the number of DONE rows of the run. */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(nativeQuery = true, value = "UPDATE app_run SET done_batches = "
        + "(SELECT count(*) FROM app_run_batch WHERE run_id = :id AND status = 'DONE'), updated_at = :now "
        + "WHERE id = :id")
    int recountDoneBatches(@Param("id") UUID id, @Param("now") Instant now);

    /** Ids of the OPEN runs with no activity since {@code limit}. */
    @Query("select r.id from RunEntity r where r.status = ru.iopump.qa.allure.entity.RunStatus.OPEN "
        + "and r.updatedAt < :limit")
    List<UUID> findIdleOpenIds(@Param("limit") Instant limit);

    /**
     * OPEN to COMPLETING, only when the run is still idle. A push that arrives after the select changes
     * {@code updated_at}, so it wins.
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(nativeQuery = true, value = "UPDATE app_run SET status = 'COMPLETING', updated_at = :now "
        + "WHERE id = :id AND status = 'OPEN' AND updated_at < :limit")
    int casIdle(@Param("id") UUID id, @Param("limit") Instant limit, @Param("now") Instant now);

    /** Success of the final generation. Returns 0 when the run is not COMPLETING any more (for example aborted). */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(nativeQuery = true, value = "UPDATE app_run SET status = 'COMPLETED', report_uuid = :reportUuid, "
        + "report_count = report_count + 1, completed_at = :now, pending_report_uuid = NULL, error = NULL, "
        + "updated_at = :now WHERE id = :id AND status = 'COMPLETING'")
    int markCompleted(@Param("id") UUID id, @Param("reportUuid") UUID reportUuid, @Param("now") Instant now);

    /** Failure of the final generation. The files stay. */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(nativeQuery = true, value = "UPDATE app_run SET status = 'FAILED', error = :error, "
        + "pending_report_uuid = NULL, updated_at = :now WHERE id = :id AND status = 'COMPLETING'")
    int markFailed(@Param("id") UUID id, @Param("error") String error, @Param("now") Instant now);

    /** Stores the id of the report that is being made. It does not change {@code updated_at}. */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(nativeQuery = true, value = "UPDATE app_run SET pending_report_uuid = :reportUuid "
        + "WHERE id = :id AND status = 'COMPLETING'")
    int setPending(@Param("id") UUID id, @Param("reportUuid") UUID reportUuid);

    /** COMPLETED or FAILED to OPEN. {@code completed_at}, {@code report_uuid} and {@code files_deleted_at} stay. */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(nativeQuery = true, value = "UPDATE app_run SET status = 'OPEN', reopened_at = :now, updated_at = :now "
        + "WHERE id = :id AND status IN ('COMPLETED','FAILED')")
    int reopen(@Param("id") UUID id, @Param("now") Instant now);

    /** Ids of the runs that were COMPLETING when the server stopped. */
    @Query("select r.id from RunEntity r where r.status = ru.iopump.qa.allure.entity.RunStatus.COMPLETING")
    List<UUID> findCompletingIds();

    /** Ids of the runs that are COMPLETING since {@code limit} or longer. */
    @Query("select r.id from RunEntity r where r.status = ru.iopump.qa.allure.entity.RunStatus.COMPLETING "
        + "and r.updatedAt < :limit")
    List<UUID> findCompletingBefore(@Param("limit") Instant limit);

    /** FAILED runs that did not change since {@code limit}. */
    @Query("select r.id from RunEntity r where r.status = ru.iopump.qa.allure.entity.RunStatus.FAILED "
        + "and r.updatedAt < :limit")
    List<UUID> findFailedBefore(@Param("limit") Instant limit);

    /**
     * COMPLETED runs that completed before {@code limit} and still have files. A run whose files were deleted and
     * that was completed again (a later {@code completed_at}) has files again.
     */
    @Query("select r.id from RunEntity r where r.status = ru.iopump.qa.allure.entity.RunStatus.COMPLETED "
        + "and r.completedAt < :limit and (r.filesDeletedAt is null or r.filesDeletedAt <= r.completedAt)")
    List<UUID> findCompletedFilesBefore(@Param("limit") Instant limit);

    /** COMPLETED, ABORTED and EXPIRED runs that did not change since {@code limit}. */
    @Query("select r.id from RunEntity r where r.status in "
        + "(ru.iopump.qa.allure.entity.RunStatus.COMPLETED, ru.iopump.qa.allure.entity.RunStatus.ABORTED, "
        + "ru.iopump.qa.allure.entity.RunStatus.EXPIRED) and r.updatedAt < :limit")
    List<UUID> findTerminalBefore(@Param("limit") Instant limit);

    /** Marks the files of a COMPLETED run as deleted. It does not change {@code updated_at}. */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(nativeQuery = true, value = "UPDATE app_run SET files_deleted_at = :now "
        + "WHERE id = :id AND status = 'COMPLETED' AND (files_deleted_at IS NULL OR files_deleted_at <= completed_at)")
    int markFilesDeleted(@Param("id") UUID id, @Param("now") Instant now);

    /** Number of rows that are COMPLETED with deleted files (0 or 1). It reads the database, not a cache. */
    @Query("select count(r) from RunEntity r where r.id = :id "
        + "and r.status = ru.iopump.qa.allure.entity.RunStatus.COMPLETED and r.filesDeletedAt is not null")
    long countCompletedWithDeletedFiles(@Param("id") UUID id);

    /** Deletes the row of a terminal run that did not change since {@code limit}. */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(nativeQuery = true, value = "DELETE FROM app_run WHERE id = :id "
        + "AND status IN ('COMPLETED','ABORTED','EXPIRED') AND updated_at < :limit")
    int deleteRow(@Param("id") UUID id, @Param("limit") Instant limit);

    /**
     * Publishes a live version: the pointer, the render time and the result count. It changes a row only when the
     * run is OPEN and the version is higher than the pointer. It never changes {@code updated_at} (the idle
     * reference of the run), and it uses no SQL time function.
     *
     * @return 1 when the version is published, 0 when the run is not OPEN or the pointer is not lower
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(nativeQuery = true, value = "UPDATE app_run SET live_version = :version, live_rendered_at = :renderedAt, "
        + "live_attempted_at = :renderedAt, live_render_ms = :renderMs, live_results = :results, "
        + "live_viewed_at = :viewedAt "
        + "WHERE id = :id AND status = 'OPEN' AND live_version < :version")
    int publishLive(@Param("id") UUID id, @Param("version") int version, @Param("renderedAt") Instant renderedAt,
                    @Param("renderMs") long renderMs, @Param("results") long results,
                    @Param("viewedAt") Instant viewedAt);

    /**
     * Records a failed live render: it moves only the attempt time and the render duration, so the failed render
     * counts for the interval. It never changes {@code live_rendered_at} (the run stays dirty and a later look
     * renders it again), {@code updated_at} or the pointer.
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(nativeQuery = true, value = "UPDATE app_run SET live_attempted_at = :attemptedAt, live_render_ms = :renderMs "
        + "WHERE id = :id AND status = 'OPEN'")
    int touchLiveAttempt(@Param("id") UUID id, @Param("attemptedAt") Instant attemptedAt,
                         @Param("renderMs") long renderMs);
}
