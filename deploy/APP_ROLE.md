# The database role of the application

Since V32 the backend uses two database users:

| | User | Used for | Variables |
|---|---|---|---|
| Application | `faultlens_app` (fixed name) | every request, the collector, the processor | `DB_USER`, `DB_PASS` |
| Schema owner | the user that owned everything until now | migrations, log partitions, retention, backups | `DB_OWNER_USER`, `DB_OWNER_PASS` |

`faultlens_app` is the second lock between the projects. Even a query that forgets its project sees
only the rows of the current one: the nine small tables have row level security, and log entries are
only reachable through the view `log_entries_scoped`. The role owns nothing, cannot create or alter
anything, and has single rights on single tables (listed in `V32__row_level_security.sql`).

It protects against a mistake in the application, not against somebody who can run SQL of their own
as this role: the current project is a setting of the connection.

PostgreSQL ignores the lock for superusers, for roles with `BYPASSRLS` and for the owner of the
tables, without saying so. The backend therefore checks its user and **does not start** with one of
those, or with one that has rights on `log_entries` itself or is a member of such a role. It checks
before the first migration, so a wrong configuration changes nothing, and again after the last one:
then also that the policies are switched on.

## New installation

- **Docker Compose (development):** nothing to do. The postgres container runs
  `deploy/postgres/01-app-role.sh` when it creates the volume.
- **Managed or own database:** create the role as below, before the first start of the backend.

## Create the role on an existing installation

The script can be repeated; it sets the password and removes attributes the role must not have. It
does not touch any data.

**Development volume** (from the repository root, with the current `docker-compose.yml`):

```bash
docker compose stop backend
docker compose up -d --wait postgres   # recreates the container with the script and the password; keeps the volume
docker compose exec postgres sh /docker-entrypoint-initdb.d/01-app-role.sh   # the one additional command
docker compose up -d --build
```

**Managed or own database**, from any machine with `psql`, as a superuser or a user with `CREATEROLE`:

```bash
read -rs FAULTLENS_APP_PASSWORD && export FAULTLENS_APP_PASSWORD   # new password, not in the shell history
read -rs PGPASSWORD && export PGPASSWORD                           # of the user below
PGHOST=db.example.com PGUSER=postgres PGDATABASE=faultlens sh deploy/postgres/01-app-role.sh
unset FAULTLENS_APP_PASSWORD PGPASSWORD
```

The script switches the server's statement log off for itself, which only a superuser may do. With any
other user (RDS, Cloud SQL, Azure and other managed services) the server can write the statement with
the **password in plain text** to its log. The script says so when it applies. Run it with a throw-away
password there, and then set the real one with psql, which sends only a hash:

```bash
psql -h db.example.com -U postgres -d faultlens -c '\password faultlens_app'
```

## Prepare the schema (only some databases)

V32 gives `faultlens_app` the right to use the schema and takes the right to create objects in it from
everybody. Only the owner of the schema can do that. In a database that was upgraded in place from
PostgreSQL 14 or older, `public` belongs to the first superuser instead, and everybody may create
objects in it. Check it as any user:

```sql
SELECT nspowner::regrole AS owner, nspacl AS rights FROM pg_namespace WHERE nspname = 'public';
```

Nothing to do when the owner is `pg_database_owner` and the schema owner of FaultLens owns the
database, or when the owner is the schema owner of FaultLens or the schema owner is a superuser.
Otherwise run as a superuser, in this order:

```sql
GRANT USAGE, CREATE ON SCHEMA public TO <schema owner of FaultLens>;
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
```

The `REVOKE` alone would also take the right from the migrations, which had it only through `PUBLIC`.
If the rights of `PUBLIC` were removed completely (`REVOKE ALL ON SCHEMA public FROM PUBLIC`), add:

```sql
GRANT USAGE ON SCHEMA public TO faultlens_app;
```

If the tables are not in `public` but in another schema (PostgreSQL uses one with the same name as the
owner by itself), `faultlens_app` must look there too. The role may set this itself:

```sql
ALTER ROLE faultlens_app IN DATABASE <database> SET search_path = <schema>;
```

The old version keeps running with all this. The backend finds a missing preparation before the first
migration and prints the statements for the database at hand.

## Extensions (V33)

V33 builds project-scoped trigram indexes on `log_entries` and needs the `btree_gin` extension (in
addition to `pg_trgm` from V18). `btree_gin` is a PostgreSQL trusted extension, so the schema owner
installs it itself (`CREATE EXTENSION IF NOT EXISTS btree_gin`) whenever it has `CREATE` on the
database.

On managed PostgreSQL services that restrict extensions — for example Azure Database for PostgreSQL
Flexible Server, where `btree_gin` must first be allow-listed in the `azure.extensions` server
parameter, or any database where an admin had to pre-create `pg_trgm` — run as a database admin
before starting the backend:

```sql
CREATE EXTENSION IF NOT EXISTS btree_gin;
```

## Configure the backend

In `.env` of the production compose file, or in the Secret of the Helm chart:

```
DB_USER=faultlens_app
DB_PASS=<the new password>
DB_OWNER_USER=<what DB_USER was until now>
DB_OWNER_PASS=<what DB_PASS was until now>
```

The owner must be the user that owns the existing tables. Never give `faultlens_app` the membership
of another role or `GRANT ... ON ALL TABLES`: the latter opens the partitions of `log_entries`, which
have no policy (the backend refuses to start then).

Connection poolers: the project is a setting of the session. PgBouncer and similar must use session
mode for `faultlens_app`, not transaction mode.

## Upgrade to V28 - V32

These migrations belong together and need **one full stop**. A rolling upgrade is not possible:

- Versions before V28 fail with the first error log after V28, because their upsert needs a unique
  constraint that V28 replaced. They also do not know the project of a row.
- Until V31 such rows landed in the default project. V32 removes the defaults, so an insert without a
  project fails with `null value in column "workspace_id"` instead.
- An old version still connects as the owner, for whom the lock does not exist.

Order:

1. Announce the downtime and take a backup as the owner (`pg_dump -Fc`, or the `db-backup` service
   with `--now`). It is the way back.
2. Create the role and, if needed, prepare the schema (above). The old version keeps running.
3. **Stop all old instances** and wait until they are gone. Compose: `docker compose stop backend`
   (with your `-f` file). Kubernetes, with `<release>` and `<namespace>` of the Helm release:

   ```bash
   kubectl -n <namespace> scale deployment <release>-backend --replicas=0
   kubectl -n <namespace> wait --for=delete pod --timeout=180s \
     -l app.kubernetes.io/name=faultlens-backend,app.kubernetes.io/instance=<release>
   ```

   `helm upgrade` alone would start the new version next to the old one. It sets the replicas again.
4. Set the four variables. Not earlier: an old instance that restarts in between would connect as
   `faultlens_app`, which has no rights yet.
5. Start the new version. It checks both users, runs V28 to V33, checks again, and only then serves
   requests. Several new instances may start together; one migrates, the others wait.
6. Verify (below).

Messages that are still in Kafka are kept and processed by the new version.

### When it does not start

| Message | Meaning |
|---|---|
| `The database user '...' of the application is a superuser` / `has BYPASSRLS` / `owns tables` / `owns the schema or the database` / `has rights on log_entries` | `DB_USER` is still the owner, or the role or one it is a member of has too many rights. Nothing was migrated. |
| `The database user '...' for migrations ... may not create tables` / `may not use the schema` / `does not own the table log_entries` | `DB_OWNER_USER` / `DB_OWNER_PASS` are missing or wrong, or only the `REVOKE` of "Prepare the schema" was run. Nothing was migrated. |
| `The migrations cannot set the rights of faultlens_app on the schema ... Run once as a superuser: ...` | "Prepare the schema" is missing. Run the statements of the message. Nothing was migrated. |
| `... of the application would not find the tables in the schema ... Run once: ALTER ROLE ...` | The tables are in another schema than the one the role looks in, see "Prepare the schema". Nothing was migrated. |
| `The database role faultlens_app is missing` | Create the role. Nothing was migrated. |
| `Could not check the database user (DB_USER)` | The role does not exist or the password is wrong. Nothing was migrated. |
| `faultlens_app role is missing, see deploy/APP_ROLE.md` | V32 itself, e.g. when Flyway runs separately. V32 was rolled back completely; create the role and start again. |
| `... sees the rows of all projects in <tables>, where row level security is off` | After the migrations: somebody switched it off. `ALTER TABLE <table> ENABLE ROW LEVEL SECURITY;` as the owner. |
| `... of the application may not use the schema ... of the tables, or has another search_path` | After the migrations. The role lost the right: `GRANT USAGE ON SCHEMA <schema> TO faultlens_app;`. Or it looks in another schema: `ALTER ROLE faultlens_app IN DATABASE <database> SET search_path = <schema>;` |

Where nothing was migrated, the old version can be started again with its old settings. After V28 it
cannot: fix the cause and start the new version again. V28 and V32 are one transaction each. V29, V30
and V31 are not, but can be repeated: after a killed process just start again; after an SQL error
Flyway has recorded the version as failed, so remove the cause and then run `flyway repair`, or as the
owner `DELETE FROM flyway_schema_history WHERE NOT success;`.

If an old instance was started by mistake while the new version runs, stop it. It connects as the
owner, so it sees all projects, and its log processing fails with the errors above. Its failed
messages are in the dead letter topic `log-raw-dlq`.

### Rollback

Stop the new version, restore the backup from step 1 into an empty database, set `DB_USER` and
`DB_PASS` back to the owner and start the old version. The role may stay. Undoing only V32 keeps the
data but also needs a version that knows V28 to V31; the statements are in the comment of
`V32__row_level_security.sql`.

## Verify

As `faultlens_app` (development: `docker compose exec postgres psql -U faultlens_app faultlens`):

```sql
SELECT count(*) FROM log_entries;                        -- ERROR: permission denied for table log_entries
SELECT count(*) FROM log_groups;                         -- 0: no project is set
SELECT set_config('app.workspace_id', '1', false), set_config('app.project_id', '1', false);
SELECT count(*) FROM log_groups;                         -- the groups of project 1 only
```

## The super owner (platform_owners)

A user in the table `platform_owners` (V46) is a super owner: no quota applies to the workspaces of
that user. The table is empty after the installation. `faultlens_app` may only read it, so the right
cannot be given through the application: the owner of the installation gives it by hand, as the
schema owner, with `deploy/super-owner.sh`:

```bash
sh deploy/super-owner.sh grant <username>    # live, activated account with a verified e-mail
sh deploy/super-owner.sh revoke <username>
sh deploy/super-owner.sh list
```

It reads the connection from `PGHOST`, `PGPORT`, `PGDATABASE`, `PGUSER` and `PGPASSWORD`; `PGUSER` is
the schema owner (`DB_OWNER_USER`). Usernames match regardless of case. Granting twice or revoking
what is not there changes nothing and exits with 1.

**Development volume:** the script is not mounted into the container, so pipe it in. Inside the
container the owner is `faultlens` (`POSTGRES_USER`), the database `faultlens`; passing them is needed
because only `01-app-role.sh` takes them from the image's variables:

```bash
docker compose exec -T -e PGUSER=faultlens -e PGDATABASE=faultlens postgres sh -s grant <username> < deploy/super-owner.sh
```

`sh -s` takes the arguments after it (`grant <username>`, `revoke <username>`, `list`).

## Backup and restore

- Back up as the owner. As `faultlens_app`, `pg_dump` fails.
- A dump contains the rights and policies of `faultlens_app`, but not the role. Create the role before
  `pg_restore`, and do not use `--no-privileges` / `--no-acl`: the application would have no rights.

## Running without the lock

`DB_ALLOW_LOCK_BYPASS=true` starts the backend although its user can bypass the lock, and logs a
warning at every start. Projects are then separated by the queries of the application alone. Use it only
for a short time, for example while the database provider creates the role; the role itself must exist
for V32 in any case. Leave it unset otherwise.
