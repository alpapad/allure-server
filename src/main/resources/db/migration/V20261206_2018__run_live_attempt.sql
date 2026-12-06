-- Live render (W09). The start time of the last live render that did not publish (a failed attempt).
-- app_run.live_rendered_at stays the start time of the last published version, so a failed first render is retried.

ALTER TABLE app_run ADD COLUMN IF NOT EXISTS live_attempted_at timestamp(6) with time zone;
