# Exploring a Spring Batch job repository with Grafana

A [Grafana](https://grafana.com) dashboard that answers the questions an operator asks about batch jobs, using nothing
but SQL queries on the Spring Batch metadata tables (`BATCH_*`) of a job repository stored in PostgreSQL, through
Grafana's [PostgreSQL data source](https://grafana.com/docs/grafana/latest/datasources/postgres/query-editor/):

- How many jobs are running right now? Is one of them stuck?
- What was the last failure, and which step failed with what error?
- Which failed jobs are still waiting to be restarted?
- Did a job silently stop running? Is a job getting slower?

There are no job metrics here (no Micrometer, no Prometheus): everything comes from what Spring Batch already persists
in its job repository.

![The overview dashboard](docs/overview.png)

This directory is self-contained:

- a `docker-compose.yml` that starts PostgreSQL and Grafana, with the schema, the data source and the dashboards
  provisioned,
- a small Maven project, `petclinic-jobs`, with a few PetClinic jobs run at random by a traffic generator, so that the
  job repository has something interesting to show (successes, failures, restarts, stopped and stuck jobs).

## Quick start

You need Docker (with Compose v2) and a JDK 17 or later (tested with JDK 25). Maven is not needed, the Maven wrapper is
included.

```shell
docker compose up -d                        # PostgreSQL and Grafana

cd petclinic-jobs
TZ=UTC ./mvnw compile exec:java             # runs the jobs, press Ctrl+C to stop
```

Open <http://localhost:3000> (user `admin`, password `admin`): the overview dashboard is the home dashboard. The first
executions appear within seconds, and it takes about ten minutes of activity to make the charts meaningful (to get
there faster, see how to tune the generator [below](#the-petclinic-jobs)).

> **The `TZ=UTC` is required.** See [Time zone](#time-zone) below. Without it, the application refuses to start.

To stop everything: `docker compose down` keeps the data, `docker compose down -v` also deletes it (do that when you
change the SQL scripts in `postgres/init`, as they only run on an empty database).

## The dashboards

Both are provisioned from `grafana/dashboards`, they use the UTC time zone and every panel is a plain SQL query that you
can read and change in Grafana's query editor (in *code* mode).

**Spring Batch · Job repository overview** has two variables: *Job* (one, several or all jobs) and *Stale after (min)*
(see [Executions left behind by a crash](#executions-left-behind-by-a-crash)).

| Panel | What it tells you | How it is computed |
|---|---|---|
| **Running** | Executions that are alive | Status `STARTING`, `STARTED` or `STOPPING`, and the job repository heard of them less than *Stale after* ago |
| **Possibly stuck** | Executions that are probably not making progress, or lost their JVM | Same statuses, but no update for more than *Stale after* |
| **Awaiting restart** | Job instances that failed and nobody restarted yet | Instances whose **last** execution is `FAILED` or `STOPPED` |
| **Failed** | Failures in the selected time range | `FAILED` executions that ended in the range |
| **Success rate** | Reliability in the selected time range | `COMPLETED / (COMPLETED + FAILED)` among the executions that ended in the range. `STOPPED` is left out: somebody asked for it. |
| **Last failed job**, **Since last failure** | The last failure, whatever the time range | Most recent `FAILED` execution |
| **Jobs at a glance** | One line per job: last status, last success and how long ago, counters and average duration of the range | Catches a job that silently stopped running: look at *since last success* |
| **Currently running** | The running executions, their current step, and a health column | Time since the last update compared to *Stale after* |
| **Awaiting restart** (table) | The failed instances, their failing step and the root cause | Last `Caused by:` line of the failing step's exit message, else its first line |
| **Recent failures** | Every failure of the time range, even those restarted since | *instance now* shows whether the instance recovered (`COMPLETED`) |
| **Executions by status** | Stacked bars per time bucket | Grouped by end time |
| **Average duration of completed executions** | One line per job | `end_time - start_time` |
| **Skipped, filtered and rolled back items** | A data quality and stability signal | Sums of the step execution counters |

The execution ids of the tables link to **Spring Batch · Job execution detail**: the job execution, its steps (with read,
filter, write, skip, commit and rollback counts), its parameters (and which ones are identifying), the other executions
of the same job instance (a restarted instance shows, for example, `FAILED` then `COMPLETED`) and the full exit
messages. Use the cell inspector (the eye icon) to read a whole stack trace.

![The execution detail dashboard](docs/execution-detail.png)

## Things worth knowing

### Time zone

Spring Batch stores `LocalDateTime.now()`, that is the **local time of the JVM**, in `TIMESTAMP WITHOUT TIME ZONE`
columns. Grafana reads such a value as UTC. If the JVM that runs your jobs is not on UTC, every timestamp of the
dashboard is shifted, and so are "5 minutes ago" and the time range filters.

This is why `petclinic-jobs` must be started with `TZ=UTC` (it checks, and refuses to start otherwise), and why the queries
compare timestamps to `NOW() AT TIME ZONE 'UTC'`. If you use these dashboards on your own job repository, run the JVMs
that write to it on UTC. Adapting all the queries to another time zone is possible but error prone.

### Executions left behind by a crash

When a JVM dies (`kill -9`, out of memory, a pod evicted), nobody gets a chance to mark its running executions as failed:
they stay `STARTED` forever. Counting `status = 'STARTED'` would report them as running for ever, so the dashboard looks
at the **heartbeat** of an execution instead: the most recent of the `LAST_UPDATED` of the job execution and of its step
executions. The job row is only updated at the start, between steps and at the end, but a step row is updated at each
chunk, so a chunk-oriented step that makes progress has a fresh heartbeat.

An execution whose heartbeat is older than *Stale after* is shown as **possibly stuck**. Two caveats:

- It is a hint, not a proof. A single long-running tasklet (one `execute` call that takes an hour) does not update the job
  repository while it runs, and shows up as stuck even though it is fine. Pick a *Stale after* that suits your jobs.
- Executions orphaned by a crash stay on the dashboard until somebody deals with them. `JobOperator#recover` (since 6.0)
  marks such an execution `FAILED` and makes it restartable, then it moves to *Awaiting restart*.

You can see it happen: while the application runs, `kill -9` its JVM, wait a minute, and set *Stale after* to 1.
A normal stop (Ctrl+C, `SIGTERM`) does not leave orphans: `petclinic-jobs` interrupts the running jobs and gives them
15 seconds to record that they failed, and the traffic generator restarts them later.

### Exit messages are truncated

A step's exit message holds the stack trace, and Spring Batch truncates it to 2500 characters (`maxVarCharLength` of the
job repository). The root cause (the last `Caused by:` line) is sometimes cut off. The error columns then show the first
line of the message, and the full (truncated) text is in the execution detail dashboard.

### What the metadata cannot tell you

- Which host, JVM or pod runs an execution: the job repository does not record it.
- Anything per item or per chunk, or the history of status changes of an execution: it only keeps the last state, and the
  counters of a step execution as of its last commit. A restart creates a **new** execution of the same instance, which is
  how the history of an instance is shown.
- Throughput in the sense of a metric (items per second). The step counters are totals.

### Performance on a large job repository

The Spring Batch schema only indexes primary keys and unique constraints. The dashboard filters on the status and the end
time and joins on the instance and execution ids, which are not indexed. On a synthetic repository of 300,000 job
executions and 600,000 step executions (about 90 days at one execution every 26 seconds):

| Panel | Without indexes | With the indexes of `postgres/optional/dashboard-indexes.sql` |
|---|---|---|
| Awaiting restart (stat / table) | more than 60 s (timed out) | 27 ms / 91 ms |
| Recent failures | 1.1 s | 1 ms |
| Running, Currently running | about 300 ms | under 1 ms |
| Jobs at a glance | 244 ms | 247 ms: it reads the whole history |
| All the others | 35 ms or less | 22 ms or less |

So the demo is fast as it is, but on a busy repository apply the optional script (after reviewing it: the indexes cost a
little on the writes of the job repository). The *Jobs at a glance* panel reads the whole history, so it grows with it:
restrict its query to a recent period if that becomes a problem.

These figures were measured once, with a throwaway script that is **not part of this project**: it loaded the synthetic
repository with `generate_series` into a PostgreSQL 17 container on a laptop and timed `EXPLAIN ANALYZE` of each panel's
query, with the time range filter set to 6 hours (one run without the indexes, with a 60 s timeout, and the best of two
with them). Take them as orders of magnitude and measure on your own data.

### Security

- Grafana connects as `grafana_ro`, a role that can only `SELECT` from the six `BATCH_*` tables (see
  `postgres/init/03-grafana-reader.sql`). It cannot read the PetClinic tables, which hold personal data (owners' emails and
  phone numbers), and its transactions are read-only with a 15 s statement timeout: a panel cannot modify the repository,
  whatever SQL it contains. Do the same on your own database.
- All the credentials here (`petclinic/petclinic`, `grafana_ro/grafana_ro`, `admin/admin`) and the exposed ports are meant
  for a laptop.
- Job parameters are visible in the execution detail dashboard: do not put secrets in job parameters.

### Versions

Developed and tested with Spring Batch 6.0.6, PostgreSQL 17 and Grafana 12.4. The queries only use the `BATCH_*` tables
and columns of the 6.x schema (which is identical in 6.1) and plain PostgreSQL features (`FILTER`, `LATERAL`,
`WITH ORDINALITY`).

## Using the dashboards on your own job repository

1. Create a read-only role, as in `postgres/init/03-grafana-reader.sql`.
2. Add a PostgreSQL data source. The dashboards refer to a data source with the UID `spring-batch-postgres`: the easiest is
   to copy `grafana/provisioning/datasources/postgres.yml` and change the connection settings. Otherwise, replace that
   UID by the one of your data source in the two JSON files.
3. Copy `grafana/dashboards/*.json` to your Grafana (provisioned, or imported from the UI).
4. The queries use the default table names (`batch_job_execution`, ...). With a table prefix, or tables outside the
   `public` schema, change the names in the queries, or set the role's `search_path`:
   `ALTER ROLE grafana_ro SET search_path = my_schema`.
5. Make sure the jobs run on UTC (see [Time zone](#time-zone)), and consider the optional indexes.

## The PetClinic jobs

The jobs run against the PetClinic tables created in `postgres/init/02-petclinic.sql` (200 owners, 334 pets and 2004 visits),
and keep their own job repository in the same database.

| Job | Steps | What it does, and what it adds to the metadata |
|---|---|---|
| `ownersExportJob` | `ownersExportStep` | Exports the owners to `target/output/owners.csv`. The reader and the writer do not save their state, so a restart exports everything again: otherwise a restart after another run rewrote the file fails with "Current file size is smaller than size at last commit". |
| `vaccinationRemindersJob` | `sendRemindersStep` | Creates a reminder for each pet whose vaccination is due in the next `daysAhead` days. Owners without an email are **filtered**, owners with a malformed one are **skipped** (fault-tolerant step), so the step has non-zero filter and skip counts. |
| `visitsReportJob` | `aggregateVisitsStep`, `publishReportStep` | Aggregates the visits of the last `monthsBack` months into a report table, then "publishes" it in a tasklet. A two-step job to see a restart resume at the failed step, and a tasklet that can hang. |

The **traffic generator** (`TrafficGenerator`) wakes up every 15 seconds and does one of these things:

- launches a job, picked at random (20% `ownersExportJob`, 45% `vaccinationRemindersJob`, 35% `visitsReportJob`) unless
  it is still running, with random parameters: `run.id` and `daysAhead` / `monthsBack` are identifying, `delayMillis` (time
  per item), `failureRate` and `hangMillis` are not;
- in 10% of the cases, restarts a job instance whose last execution `FAILED` or `STOPPED` instead (a restarted instance
  does not fail again: each instance fails at most once);
- in 5% of the cases, also stops a running job (`STOPPED`);

and in addition, 15% of the launched runs are set up to fail with an injected exception, and 5% of the `visitsReportJob` runs
hang for 7 minutes in `publishReportStep`, without updating the job repository: after the *Stale after* delay, they show up
as possibly stuck.

At most one execution of each job runs at a time, so up to three executions run concurrently. The generator tracks them in
memory, not in the job repository, so that orphans of a crash do not block their job.

Everything is tuned in `petclinic-jobs/src/main/resources/application.properties`, and each property can be overridden on
the command line, for example to get more data faster:

```shell
TZ=UTC ./mvnw compile exec:java -Dgenerator.interval-ms=4000 -Dgenerator.restart-probability=0.05
```

## Layout

```
├── docker-compose.yml                       PostgreSQL 17 and Grafana 12.4
├── postgres/
│   ├── init/                                run once, on an empty database
│   │   ├── 01-spring-batch-schema.sql         the job repository schema (schema-postgresql.sql, same in 6.0.x and 6.1)
│   │   ├── 02-petclinic.sql                   PetClinic tables and seed data
│   │   └── 03-grafana-reader.sql              the read-only role used by Grafana
│   └── optional/dashboard-indexes.sql       indexes for a large job repository, not applied by default
├── grafana/
│   ├── provisioning/                        the data source and the dashboards provider
│   └── dashboards/                          the two dashboards (JSON)
├── scripts/check-dashboards.py              runs every query of the dashboards through Grafana, to check a change
└── petclinic-jobs/                          the Maven project: jobs and traffic generator
```

## Working on the dashboards

- The JSON files are the source of truth: they are maintained by hand, not generated. Edit a panel in Grafana and export
  it, or edit the file.
- Grafana reloads `grafana/dashboards/*.json` every 10 seconds. Changes made in the UI are not written back to the files:
  use *Export → Export as JSON* and replace the file.
- The panels use these Grafana macros: `$__timeFilter(column)` (the time range), `$__timeGroupAlias(column, $__interval)`
  (time buckets, with a `metric` column to get one series per value) and the variables `$job_name` (multi-value, so
  used as `IN ($job_name)`), `$stale_after_minutes` and `$execution_id`. See the
  [query editor documentation](https://grafana.com/docs/grafana/latest/datasources/postgres/query-editor/).
- A few definitions are repeated in several panels, so changing one means changing all its copies:

  | Definition | Panels |
  |---|---|
  | The heartbeat of an execution (`GREATEST(e.last_updated, ...)`) and the *Stale after* threshold | Running, Possibly stuck, Currently running |
  | "The last execution of its job instance" (`e.job_execution_id = (SELECT max(...) ...)`) | Awaiting restart (stat and table) |
  | The root cause of a failure (the `regexp_split_to_table` expression) | Awaiting restart (table), Recent failures |

### Checking the dashboards after a change

`scripts/check-dashboards.py` (Python 3, standard library only) runs every query of the dashboards through Grafana's own
query API, the way the browser does: the macros are expanded, the data source's credentials are used (so the read-only
role is exercised too) and the variables are replaced by real values (it runs the variable queries as well: *Job* is all
the jobs, *Job execution* the latest one). Grafana and PostgreSQL must be running.

```shell
python3 scripts/check-dashboards.py        # Grafana on http://localhost:3000, user admin
```

It reads the JSON **files**, not what is in Grafana, so export your changes from the UI first. It exits with code 1, and
tells which panel and why, when:

- a query is rejected: a syntax error, an unknown table or column, a missing permission, a time series without a time
  column...
- a query uses a variable that its dashboard does not define,
- a link points to a dashboard that Grafana does not have, or sets a variable that the target does not define.

Useful options: `--panel TEXT` (only the panels whose title contains TEXT), `--var NAME=VALUE` (instead of the default
value of a variable, for example `--var execution_id=42` to check the detail dashboard on a failed execution), `-v` (show
the first rows of each result), `--url`, `--user` and `--password` (or `GRAFANA_URL`, `GRAFANA_USER` and
`GRAFANA_PASSWORD`) and `--from` / `--to`.

What it cannot do: tell whether a result is *right*, or how a panel looks. On an empty job repository (right after
`docker compose up`) most queries return no rows, so it only proves that they are valid SQL: run the jobs for a minute
before trusting it for a change in the logic of a query.

## Troubleshooting

- *"No data" everywhere*: is `petclinic-jobs` running, and does the time range (top right) include its first executions?
- *The application fails with "The JVM time zone is ... but it must be UTC"*: start it with `TZ=UTC`.
- *Warnings about `sun.misc.Unsafe` when starting the application on a recent JDK*: they come from Maven 3.9.9 itself,
  they are harmless.
- *Port 5432 or 3000 is already in use*: stop the other service, or change the ports in `docker-compose.yml` (and the
  `db.url` property of the application for PostgreSQL).
- *The SQL scripts or the schema changed but nothing happens*: they only run on an empty database,
  use `docker compose down -v`.
