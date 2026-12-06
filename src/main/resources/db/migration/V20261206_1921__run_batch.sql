-- Batches of a run (W08). One row for each (run, batch) that pushed files or called "done".
-- app_run.done_batches is the number of rows with status DONE.
-- No foreign key: the rows are deleted together with the run row by the retention job.

CREATE TABLE IF NOT EXISTS app_run_batch (
    run_id uuid NOT NULL,
    batch_id varchar(64) NOT NULL,
    status varchar(16) NOT NULL,
    file_count bigint NOT NULL DEFAULT 0,
    byte_count bigint NOT NULL DEFAULT 0,
    created_at timestamp(6) with time zone NOT NULL,
    done_at timestamp(6) with time zone,
    CONSTRAINT pk_app_run_batch PRIMARY KEY (run_id, batch_id)
);
