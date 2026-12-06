-- Live render (W09). The number of result files in the live version that is published now.
-- app_run.live_version is the version number. live_results is the count of results that this version shows.

ALTER TABLE app_run ADD COLUMN IF NOT EXISTS live_results bigint NOT NULL DEFAULT 0;
