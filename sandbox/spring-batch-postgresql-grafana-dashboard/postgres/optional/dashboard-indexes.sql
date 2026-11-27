-- OPTIONAL: indexes that keep the dashboard queries fast on a large job repository.
--
-- The Spring Batch schema only indexes primary keys and unique constraints: the status, the end time and
-- the foreign keys that the dashboard filters and joins on are not indexed. That is fine for the demo
-- (a few thousand executions) but not for a busy repository. Measured on a synthetic repository of 300,000
-- job executions and 600,000 step executions (about 90 days at one execution every 26 seconds):
--
--   panel                         without these indexes     with these indexes
--   Awaiting restart (stat)       more than 60 s (timeout)  27 ms
--   Awaiting restart (table)      more than 60 s (timeout)  91 ms
--   Recent failures               1.1 s                     1 ms
--   Running, Currently running    about 300 ms              under 1 ms
--   all the other panels          35 ms or less             22 ms or less
--   Jobs at a glance              244 ms                    247 ms (it reads the whole history)
--
-- These indexes slow down the writes of the job repository a little and take space: review them before
-- applying them to a production database. CONCURRENTLY does not block writes while the index is built
-- (it is slower, and cannot run inside a transaction block).
--
-- Usage: docker compose exec -T postgres psql -U petclinic -d petclinic < postgres/optional/dashboard-indexes.sql

-- status and time range filters (Running, Possibly stuck, Failed, Success rate, Recent failures, ...)
CREATE INDEX CONCURRENTLY IF NOT EXISTS batch_job_execution_status_end_time_idx
	ON batch_job_execution (status, end_time);
CREATE INDEX CONCURRENTLY IF NOT EXISTS batch_job_execution_end_time_idx
	ON batch_job_execution (end_time);

-- executions of a job instance (Awaiting restart, Recent failures: "is it the last execution of its instance?")
CREATE INDEX CONCURRENTLY IF NOT EXISTS batch_job_execution_job_instance_id_idx
	ON batch_job_execution (job_instance_id);

-- steps of a job execution (heartbeat of the running executions, failing step of the failed ones)
CREATE INDEX CONCURRENTLY IF NOT EXISTS batch_step_execution_job_execution_id_idx
	ON batch_step_execution (job_execution_id);

-- step counters over time (Skipped, filtered and rolled back items)
CREATE INDEX CONCURRENTLY IF NOT EXISTS batch_step_execution_end_time_idx
	ON batch_step_execution (end_time);
