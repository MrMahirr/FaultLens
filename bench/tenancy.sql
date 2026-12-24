-- P11 / 8 benchmark: the API's log and group queries with many projects in one database, as the
-- restricted role faultlens_app (log_entries through its view, log_groups with row level security).
-- Target: p95 < 200 ms per request with 50M entries of 50 projects.
--
-- Runs in a throwaway PostgreSQL 18 (NOT an app database: it creates the whole schema), from the
-- repository root:
--
--   docker run -d --name faultlens-p11-bench --shm-size=2g -e POSTGRES_USER=faultlens \
--     -e POSTGRES_PASSWORD=bench postgres:18-alpine \
--     -c shared_buffers=4GB -c max_wal_size=16GB -c random_page_cost=1.1
--   docker cp deploy/postgres/01-app-role.sh faultlens-p11-bench:/app-role.sh
--   docker cp faultlens-backend/api/src/main/resources/db/migration faultlens-p11-bench:/migration
--   docker cp bench/tenancy.sql faultlens-p11-bench:/tenancy.sql
--   docker exec -e FAULTLENS_APP_PASSWORD=bench faultlens-p11-bench sh /app-role.sh
--   docker exec faultlens-p11-bench psql -U faultlens -v rows=50000000 -v days=30 -f /tenancy.sql
--   (again on the loaded data: add -v load=0)
--   docker rm -f -v faultlens-p11-bench
--
-- A quick look at the density of the big one: -v rows=1700000 -v days=1 (one of its 30 days).
--
-- The schema is the real one: the SQL migrations V1 to V32 plus the indexes that V26, V29 and V33
-- build in Java. The statements are the ones Hibernate sends (spring.jpa.show-sql), prepared like the
-- JDBC driver does; one "request" is everything the endpoint runs, with the scope of the checkout.
\set ON_ERROR_STOP on
\pset pager off
\if :{?load}
\else
\set load 1
\endif
\if :load

-- 1. Schema --------------------------------------------------------------------------------------
\setenv PGUSER :USER
\setenv PGDATABASE :DBNAME
\! for f in $(ls /migration/*.sql | sort -V); do tx=-1; [ -f "$f.conf" ] && tx=; sed 's/${app_role}/faultlens_app/g' "$f" | PGOPTIONS='-c client_min_messages=warning' psql -X -q -v ON_ERROR_STOP=1 $tx -o /dev/null -f - || { echo "FAILED: $f"; exit 1; }; done
\if :SHELL_ERROR
  DO $$ BEGIN RAISE EXCEPTION 'The migrations failed, see above (is the database empty, does the role exist?)'; END $$;
\endif
CREATE INDEX idx_log_entries_context ON log_entries (source_id, pod_name, timestamp, id);
CREATE INDEX idx_log_entries_project ON log_entries (project_id, timestamp DESC, id DESC);
CREATE EXTENSION IF NOT EXISTS btree_gin;
CREATE INDEX idx_log_entries_project_message_trgm ON log_entries USING gin (project_id, lower(message) gin_trgm_ops);
CREATE INDEX idx_log_entries_project_raw_line_trgm ON log_entries USING gin (project_id, lower(raw_line) gin_trgm_ops);
DROP INDEX idx_log_entries_message_trgm;
DROP INDEX idx_log_entries_raw_line_trgm;
SELECT faultlens_ensure_log_partitions(current_date - :days - 1, current_date + 1) AS partitions_created;

-- 2. Data ----------------------------------------------------------------------------------------
\timing on
SET session_replication_role = replica; -- no foreign key checks while loading
SET maintenance_work_mem = '1GB';
SELECT setseed(0.42);

-- 10 workspaces with 5 projects each (ids 1 to 50), 3 sources and 2,000 groups per project.
INSERT INTO workspaces (slug, name, type) SELECT 'bench-' || w, 'Bench ' || w, 'COMPANY' FROM generate_series(2, 10) w;
INSERT INTO projects (workspace_id, slug, name)
SELECT 1 + (p - 1) / 5, 'bench-' || p, 'Bench ' || p FROM generate_series(2, 50) p;
INSERT INTO log_sources (id, workspace_id, project_id, name, type, enabled)
SELECT (p - 1) * 3 + s, 1 + (p - 1) / 5, p, 'source-' || s, 'HTTP', false
  FROM generate_series(1, 50) p, generate_series(1, 3) s;
INSERT INTO log_groups (id, workspace_id, project_id, fingerprint, first_message, severity, count, source_id, status,
                        first_seen_at, last_seen_at)
SELECT (p - 1) * 2000 + g, 1 + (p - 1) / 5, p, md5(p || '-' || g), 'Connection refused: db-' || g, 'ERROR', g,
       (p - 1) * 3 + 1 + g % 3, (ARRAY['UNRESOLVED', 'UNRESOLVED', 'RESOLVED', 'IGNORED'])[1 + g % 4],
       now() - interval '60 days', now() - random() * make_interval(days => :days)
  FROM generate_series(1, 50) p, generate_series(1, 2000) g;

-- Indexes are built after the load: the trigram ones would multiply its time.
CREATE TEMP TABLE index_definitions AS
SELECT c.relname, replace(pg_get_indexdef(c.oid), ' ON ONLY ', ' ON ') AS definition -- with the partitions
  FROM pg_index i JOIN pg_class c ON c.oid = i.indexrelid
 WHERE i.indrelid = 'log_entries'::regclass AND NOT i.indisprimary;
SELECT format('DROP INDEX %I', relname) FROM index_definitions \gexec

-- Project k gets ln((k+1)/k) / ln(51) of the rows: 18 % for the first, 0.5 % for the last.
INSERT INTO log_entries (workspace_id, project_id, source_id, group_id, severity, message, raw_line, pod_name,
                         service_name, timestamp)
SELECT 1 + (p - 1) / 5, p, (p - 1) * 3 + 1 + g % 3, CASE WHEN kind >= 85 THEN (p - 1) * 2000 + 1 + g % 2000 END,
       severity, message, ts || ' ' || severity || ' ' || message, 'pod-' || g % 20, 'svc-' || g % 3, ts
  FROM (SELECT g, floor(exp(random() * ln(51)))::int AS p, floor(random() * 100)::int AS kind,
               floor(random() * 1000000)::int AS n, now() - random() * make_interval(days => :days) AS ts
          FROM generate_series(1, :rows) g) r,
       LATERAL (SELECT CASE WHEN kind < 70 THEN 'INFO' WHEN kind < 85 THEN 'WARN' ELSE 'ERROR' END AS severity,
                       CASE WHEN kind < 40 THEN 'GET /api/v1/orders/' || n || ' 200 in ' || n % 900 || 'ms'
                            WHEN kind < 70 THEN 'User u' || n || ' logged in from 10.0.' || n % 255 || '.' || g % 255
                            WHEN kind < 85 THEN 'Slow query on orders took ' || n % 9000 || 'ms (threshold 500ms)'
                            WHEN kind < 95 THEN 'Connection refused: db-' || n % 50 || '.internal:5432 after ' || n % 900 || 'ms'
                            ELSE 'Timeout waiting for lock on account u' || n || ' after ' || n % 900 || 'ms' END AS message) m;
SELECT definition FROM index_definitions ORDER BY relname \gexec
SET session_replication_role = origin;
SELECT count(*) = (SELECT count(*) FROM index_definitions) AS indexes_complete
  FROM pg_index WHERE indrelid = 'log_entries'::regclass AND NOT indisprimary AND indisvalid \gset
\if :indexes_complete
\else
  DO $$ BEGIN RAISE EXCEPTION 'An index of log_entries is missing or invalid: the timings would be worthless'; END $$;
\endif
VACUUM ANALYZE log_entries;
VACUUM ANALYZE log_groups;
VACUUM ANALYZE log_sources;
\timing off
\else
-- Upgrade a database loaded before V33: idempotent, skipped once the new indexes are in place.
SELECT to_regclass('idx_log_entries_project_message_trgm') IS NULL
    OR to_regclass('idx_log_entries_project_raw_line_trgm') IS NULL
    OR to_regclass('idx_log_entries_message_trgm') IS NOT NULL
    OR to_regclass('idx_log_entries_raw_line_trgm') IS NOT NULL AS needs_v33 \gset
\if :needs_v33
\timing on
SET maintenance_work_mem = '1GB';
CREATE EXTENSION IF NOT EXISTS btree_gin;
CREATE INDEX IF NOT EXISTS idx_log_entries_project_message_trgm
    ON log_entries USING gin (project_id, lower(message) gin_trgm_ops);
CREATE INDEX IF NOT EXISTS idx_log_entries_project_raw_line_trgm
    ON log_entries USING gin (project_id, lower(raw_line) gin_trgm_ops);
DROP INDEX IF EXISTS idx_log_entries_message_trgm;
DROP INDEX IF EXISTS idx_log_entries_raw_line_trgm;
ANALYZE log_entries;
\timing off
\endif
\endif

SELECT count(*) AS projects, sum(n) AS entries, max(n) AS largest, min(n) AS smallest
  FROM (SELECT count(*) AS n FROM log_entries GROUP BY project_id) x;
SELECT pg_size_pretty(sum(pg_table_size(relid))) AS "table", pg_size_pretty(sum(pg_indexes_size(relid))) AS indexes
  FROM pg_partition_tree('log_entries') WHERE isleaf;
-- "Now" is the end of the data, so a later run with load=0 measures the same window.
SELECT max(timestamp) AS now FROM log_entries \gset
-- Entries to open the context of; read as the owner, the application gets them from its list.
SELECT string_agg(id::text, ',') AS anchors_1 FROM (SELECT id FROM log_entries WHERE project_id = 1 AND id % 97 = 0 LIMIT 200) x \gset
SELECT string_agg(id::text, ',') AS anchors_7 FROM (SELECT id FROM log_entries WHERE project_id = 7 AND id % 97 = 0 LIMIT 200) x \gset
SELECT string_agg(id::text, ',') AS anchors_50 FROM (SELECT id FROM log_entries WHERE project_id = 50 AND id % 97 = 0 LIMIT 200) x \gset

-- 3. The application -----------------------------------------------------------------------------
\connect - faultlens_app
\pset pager off
SELECT session_user, current_user;
\set entry 'le1_0.id,le1_0.cluster,le1_0.container_name,le1_0.created_at,le1_0.group_id,le1_0.message,le1_0.namespace,le1_0.parsed_message,le1_0.pod_name,le1_0.project_id,le1_0.raw_line,le1_0.service_name,le1_0.severity,le1_0.source_id,le1_0.stack_trace,le1_0.timestamp,le1_0.workspace_id'
\set searched '(lower(le1_0.message) like $3 escape '''' or lower(le1_0.raw_line) like $4 escape '''')'
\set grouped 'lg1_0.project_id=$1 and lg1_0.status in ($2,$3) and lg1_0.merged_into_id is null and ($4 is null or lg1_0.severity=$4) and ($5 is null or (lg1_0.assignee is not null and lg1_0.assignee_user_id=$6) or (lg1_0.assignee_user_id is null and lg1_0.assignee=$5))'

PREPARE scope(text, text) AS SELECT set_config('app.workspace_id', $1, false), set_config('app.project_id', $2, false), set_config('app.system', '', false);
PREPARE list(bigint, timestamptz, bigint, bigint) AS select :entry from log_entries_scoped le1_0 where le1_0.project_id=$1 and le1_0.timestamp>=$2 order by le1_0.timestamp desc offset $3 rows fetch first $4 rows only;
PREPARE list_count(bigint, timestamptz) AS select count(le1_0.id) from log_entries_scoped le1_0 where le1_0.project_id=$1 and le1_0.timestamp>=$2;
-- Text search uses slice pagination (fetch size + 1 rows, no COUNT(*)): counting frequent substring
-- matches in the largest project visits tens of thousands of rows while the page itself takes < 1 ms.
PREPARE search(bigint, timestamptz, text, text, bigint, bigint) AS select :entry from log_entries_scoped le1_0 where le1_0.project_id=$1 and le1_0.timestamp>=$2 and :searched order by le1_0.timestamp desc offset $5 rows fetch first $6 rows only;
PREPARE entry(bigint, bigint) AS select :entry from log_entries_scoped le1_0 where le1_0.id=$1 and le1_0.project_id=$2;
PREPARE older(bigint, bigint, text, timestamptz, bigint, timestamptz, int) AS SELECT * FROM log_entries_scoped WHERE project_id = $1 AND source_id = $2 AND pod_name = $3 AND (timestamp, id) < ($4, $5) AND timestamp BETWEEN $6 AND $4 ORDER BY timestamp DESC, id DESC LIMIT $7;
PREPARE newer(bigint, bigint, text, timestamptz, bigint, timestamptz, int) AS SELECT * FROM log_entries_scoped WHERE project_id = $1 AND source_id = $2 AND pod_name = $3 AND (timestamp, id) > ($4, $5) AND timestamp BETWEEN $4 AND $6 ORDER BY timestamp, id LIMIT $7;
PREPARE groups(bigint, text, text, text, text, bigint, bigint) AS select lg1_0.* from log_groups lg1_0 where :grouped order by lg1_0.last_seen_at desc,lg1_0.id fetch first $7 rows only;
PREPARE groups_count(bigint, text, text, text, text, bigint) AS select count(lg1_0.id) from log_groups lg1_0 where :grouped;

CREATE TEMP TABLE timings (request text, project int, ms double precision);
SELECT set_config('bench.now', :'now', false), set_config('bench.anchors_1', :'anchors_1', false),
       set_config('bench.anchors_7', :'anchors_7', false), set_config('bench.anchors_50', :'anchors_50', false) \g /dev/null

-- One request of the API; every statement is sent like the driver does it, results are fetched.
CREATE FUNCTION pg_temp.request(kind text, p int) RETURNS void LANGUAGE plpgsql AS $$
DECLARE
    since timestamptz := current_setting('bench.now')::timestamptz - interval '24 hours';
    rare text := '%u' || 100000 + floor(random() * 900000)::int || '%';
    anchors bigint[] := string_to_array(current_setting('bench.anchors_' || p), ',')::bigint[];
    anchor record;
    started timestamptz;
BEGIN
    started := clock_timestamp();
    EXECUTE format('EXECUTE scope(%L, %L)', 1 + (p - 1) / 5, p);
    CASE kind
        WHEN 'list' THEN
            EXECUTE format('EXECUTE list(%s, %L, 0, 20)', p, since);
            EXECUTE format('EXECUTE list_count(%s, %L)', p, since);
        WHEN 'search rare' THEN
            -- Slice query: page size 20 -> fetch 21 rows to determine has_next, no count query.
            EXECUTE format('EXECUTE search(%s, %L, %L, %L, 0, 21)', p, since, rare, rare);
        WHEN 'search frequent' THEN
            EXECUTE format('EXECUTE search(%s, %L, %L, %L, 0, 21)', p, since, '%connection refused%', '%connection refused%');
        WHEN 'context' THEN
            EXECUTE format('EXECUTE entry(%s, %s)', anchors[1 + floor(random() * cardinality(anchors))::int], p) INTO STRICT anchor;
            EXECUTE format('EXECUTE older(%s, %s, %L, %L, %s, %L, 51)', p, anchor.source_id, anchor.pod_name, anchor.timestamp,
                           anchor.id, anchor.timestamp - interval '60 minutes');
            EXECUTE format('EXECUTE newer(%s, %s, %L, %L, %s, %L, 51)', p, anchor.source_id, anchor.pod_name, anchor.timestamp,
                           anchor.id, anchor.timestamp + interval '60 minutes');
        WHEN 'groups' THEN
            EXECUTE format('EXECUTE groups(%s, ''UNRESOLVED'', ''RESOLVED'', NULL, NULL, NULL, 20)', p);
            EXECUTE format('EXECUTE groups_count(%s, ''UNRESOLVED'', ''RESOLVED'', NULL, NULL, NULL)', p);
    END CASE;
    INSERT INTO timings VALUES (kind, p, 1000 * extract(epoch FROM clock_timestamp() - started));
END $$;

-- Largest, medium and smallest project, 40 requests each after a warm-up, in turn: the pool mixes
-- projects on a connection as well. Enough calls for PostgreSQL to consider generic plans.
SELECT pg_temp.request(kind, p) FROM unnest(ARRAY['list', 'search rare', 'search frequent', 'context', 'groups']) kind,
       unnest(ARRAY[1, 7, 50]) p, generate_series(1, 5) \g /dev/null
TRUNCATE timings;
SELECT pg_temp.request(kind, p) FROM unnest(ARRAY['list', 'search rare', 'search frequent', 'context', 'groups']) kind,
       generate_series(1, 40) run, unnest(ARRAY[1, 7, 50]) p \g /dev/null

SELECT request, CASE project WHEN 1 THEN '1 (largest)' WHEN 7 THEN '7 (medium)' ELSE '50 (smallest)' END AS project,
       round(percentile_cont(0.5) WITHIN GROUP (ORDER BY ms)::numeric, 1) AS p50_ms,
       round(percentile_cont(0.95) WITHIN GROUP (ORDER BY ms)::numeric, 1) AS p95_ms,
       round(max(ms)::numeric, 1) AS max_ms,
       CASE WHEN percentile_cont(0.95) WITHIN GROUP (ORDER BY ms) < 200 THEN 'ok' ELSE 'TOO SLOW' END AS target
  FROM timings t GROUP BY request, t.project ORDER BY request, t.project;

-- 4. Plans ---------------------------------------------------------------------------------------
-- To check: the project separation is evaluated once (the view: a "One-Time Filter" with the project and
-- an "InitPlan" for its workspace; the policy: three "InitPlan"), a count of the list is an "Index Only
-- Scan", a rare search uses the trigram indexes, and only the partitions of the window are read.
EXECUTE scope('2', '7') \g /dev/null
\set plan 'EXPLAIN (ANALYZE, COSTS OFF, BUFFERS OFF, SUMMARY ON)'
SELECT :'now'::timestamptz - interval '24 hours' AS since \gset
SELECT split_part(:'anchors_7', ',', 1) AS anchor \gset
EXECUTE entry(:anchor, 7) \gset anchor_
SELECT :'anchor_timestamp'::timestamptz - interval '60 minutes' AS bound \gset
:plan EXECUTE list(7, :'since', 0, 20);
:plan EXECUTE list_count(7, :'since');
:plan EXECUTE search(7, :'since', '%u424242%', '%u424242%', 0, 21);
:plan EXECUTE search(7, :'since', '%connection refused%', '%connection refused%', 0, 21);
:plan EXECUTE older(7, :anchor_source_id, :'anchor_pod_name', :'anchor_timestamp', :anchor_id, :'bound', 51);
:plan EXECUTE groups(7, 'UNRESOLVED', 'RESOLVED', NULL, NULL, NULL, 20);
