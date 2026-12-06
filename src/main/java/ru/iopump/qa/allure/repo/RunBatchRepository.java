package ru.iopump.qa.allure.repo;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import ru.iopump.qa.allure.entity.RunBatchEntity;

import java.time.Instant;
import java.util.UUID;

/**
 * Batches of the runs. Each update is one short transaction. No query uses the SQL clock: the time is a
 * parameter.
 */
@Repository
public interface RunBatchRepository extends JpaRepository<RunBatchEntity, RunBatchEntity.Key> {

    /**
     * Makes the row when it does not exist. Two parallel calls can both pass the check: the second insert then
     * fails with a duplicate key, and the caller ignores that error.
     *
     * @return 1 when a row was made
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(nativeQuery = true, value = "INSERT INTO app_run_batch (run_id, batch_id, status, file_count, byte_count, "
        + "created_at) SELECT :runId, :batchId, 'OPEN', 0, 0, :now WHERE NOT EXISTS "
        + "(SELECT 1 FROM app_run_batch WHERE run_id = :runId AND batch_id = :batchId)")
    int insertIfAbsent(@Param("runId") UUID runId, @Param("batchId") String batchId, @Param("now") Instant now);

    /** DONE to OPEN. Returns 1 when the batch was DONE. */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(nativeQuery = true, value = "UPDATE app_run_batch SET status = 'OPEN', done_at = NULL "
        + "WHERE run_id = :runId AND batch_id = :batchId AND status = 'DONE'")
    int reopenBatch(@Param("runId") UUID runId, @Param("batchId") String batchId);

    /** OPEN to DONE. Returns 1 when the batch was OPEN. */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(nativeQuery = true, value = "UPDATE app_run_batch SET status = 'DONE', done_at = :now "
        + "WHERE run_id = :runId AND batch_id = :batchId AND status = 'OPEN'")
    int markDone(@Param("runId") UUID runId, @Param("batchId") String batchId, @Param("now") Instant now);

    @Query(nativeQuery = true, value = "SELECT count(*) FROM app_run_batch WHERE run_id = :runId AND status = 'DONE'")
    long countDone(@Param("runId") UUID runId);

    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(nativeQuery = true, value = "DELETE FROM app_run_batch WHERE run_id = :runId")
    int deleteByRunId(@Param("runId") UUID runId);
}
