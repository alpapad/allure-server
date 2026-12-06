-- Runs (W07). One run is one open report build that many clients fill with result files.
-- The table has all columns of the design (section 13), also those that W08 and W09 use, so no later task changes it.
-- Names: "live" is not used as a column name (live_enabled), "value", "key", "user" and "unknown" are keywords in H2.
-- No foreign keys: a run row can stay when its report is deleted.

CREATE TABLE IF NOT EXISTS app_run (
    id uuid NOT NULL,
    version bigint NOT NULL DEFAULT 0,
    path varchar(255) NOT NULL,
    external_id varchar(128) NOT NULL,
    status varchar(16) NOT NULL,
    expected_batches integer NOT NULL DEFAULT 0,
    done_batches integer NOT NULL DEFAULT 0,
    file_count bigint NOT NULL DEFAULT 0,
    result_count bigint NOT NULL DEFAULT 0,
    byte_count bigint NOT NULL DEFAULT 0,
    live_enabled boolean NOT NULL DEFAULT false,
    live_version integer NOT NULL DEFAULT 0,
    live_rendered_at timestamp(6) with time zone,
    live_viewed_at timestamp(6) with time zone,
    live_render_ms bigint NOT NULL DEFAULT 0,
    base_url varchar(512),
    executor_info varchar(4000),
    report_uuid uuid,
    report_count integer NOT NULL DEFAULT 0,
    pending_report_uuid uuid,
    files_deleted_at timestamp(6) with time zone,
    created_by varchar(128) NOT NULL,
    error varchar(1024),
    created_at timestamp(6) with time zone NOT NULL,
    updated_at timestamp(6) with time zone NOT NULL,
    last_file_at timestamp(6) with time zone,
    completed_at timestamp(6) with time zone,
    reopened_at timestamp(6) with time zone,
    CONSTRAINT pk_app_run PRIMARY KEY (id)
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_app_run_path_external ON app_run (path, external_id);
CREATE INDEX IF NOT EXISTS ix_app_run_status ON app_run (status);
CREATE INDEX IF NOT EXISTS ix_app_run_path_created ON app_run (path, created_at DESC);
