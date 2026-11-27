-- Read-only role used by Grafana.
-- It can only SELECT from the Spring Batch metadata tables: it has no access to
-- the PetClinic tables (owners' emails and phone numbers are personal data) and
-- it cannot write, even if someone types a destructive query in a panel.

CREATE ROLE grafana_ro LOGIN PASSWORD 'grafana_ro';

ALTER ROLE grafana_ro SET default_transaction_read_only = on;
ALTER ROLE grafana_ro SET statement_timeout = '15s';

GRANT CONNECT ON DATABASE petclinic TO grafana_ro;
GRANT USAGE ON SCHEMA public TO grafana_ro;

GRANT SELECT ON
	batch_job_instance,
	batch_job_execution,
	batch_job_execution_params,
	batch_job_execution_context,
	batch_step_execution,
	batch_step_execution_context
TO grafana_ro;
