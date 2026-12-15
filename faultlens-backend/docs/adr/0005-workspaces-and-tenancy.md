# ADR 0005 — Workspaces and tenancy

- Status: accepted
- Date: 2026-12-13
- Plan: P11

## Context

FaultLens needs personal and company workspaces, workspace membership, and project-level access while retaining one shared application database. Project membership determines which projects a user may access. Log search is a hot path where tenant isolation must preserve indexed search performance.

## Decision

Use shared tables with non-null `workspace_id` and/or `project_id` on tenant-owned records. Requests identify a project in `X-FaultLens-Project`; the API checks workspace and project membership, derives the effective roles, and establishes the database tenant context for the transaction. The database also enforces isolation: row-level security applies to smaller tenant tables, and restricted database privileges prevent application code from bypassing the scoped access path.

For `log_entries`, use a restricted `log_entries_scoped` view rather than row-level security. A PostgreSQL 18 measurement on 1 million rows across 50 projects, searching for a rare term, measured 49.7 ms with RLS and 0.28 ms with the view. Under RLS, PostgreSQL did not use the trigram index for the non-leakproof `LIKE` predicate; the view retained indexed search. The application role is to have no direct table access and only the scoped view privileges.

`log_entries` carries `workspace_id` and `project_id` but has no project foreign key in V28, because adding or validating a foreign key on its partitioned parent would scan the partitions; the scoped view and its privileges are its tenant boundary.

Keep account identity in the application using Spring Security rather than introducing Keycloak. JWT `sub` is the decimal user id, and `username` is a separate claim. The stable id prevents a token issued before a username rename from resolving to a later owner of the released name. Existing controller-facing principal names remain the username. Own-account operations and self-management checks use the authenticated id. Tokens from the old username-subject format are rejected and must be renewed through the refresh cookie.

Workspace and project tables, workspace and project memberships, and `workspace_id` / `project_id` columns on the tenant-owned tables have been implemented. So has request-scoped project selection: user requests name their project in `X-FaultLens-Project` and run with the role of the membership, API keys run in the project of their key, and the statistics cache, the live log and in-app notifications are separated by project. Sources, alarm rules, deployments and API keys are created in the project of the request. Every application query and write names its project (P11 / 7). The repositories of project data offer no query without it; `ProjectRepositoryArchitectureTest` checks this and lists the exceptions. Among them is `save()`, which writes the project set on the entity and is meant for new entities and those read through the repository; `ProjectMoveGuard` refuses an entity update whose workspace or project differs from the stored row. SQL through `JdbcTemplate` or `EntityManager` is not covered by either: it relies on review, on `ProjectQueryIsolationIT` and on the database. Alarms are sent only to users with access to the project at that moment.

The second lock is in the database (P11 / 8, V32). The application connects as `faultlens_app`, which owns nothing; migrations, partitions and retention use the schema owner. Nine tables have a row-level security policy for this role, `log_entries` is reachable only through `log_entries_scoped`, and the role has single rights on single tables, without default privileges. Decisions:

- The backend refuses to start when its user could bypass the lock (superuser, `BYPASSRLS`, owner of tables, schema or database, rights on `log_entries` itself, row-level security switched off), because PostgreSQL would not report it. `DB_ALLOW_LOCK_BYPASS=true` is the explicit exception.
- The view is not a `security_barrier`. The barrier holds back the search condition and with it the trigram indexes: with 1.7 million entries in the searched day, p95 of a rare search in the largest of 50 projects was 684 ms instead of 19 ms (`bench/tenancy.sql`). It protects against hostile SQL functions; who can run SQL as this role can also set `app.project_id`. The lock is against a forgotten project in a query, not against SQL injection.
- The view has no system scope and no right to update: nothing in the application reads the entries of several projects or changes an entry.
- The view and the policies use the same condition, project and workspace, but the view does not compare the workspace of every row it reads. No index contains it, so counts would have to read the table, and the planner underestimates the rows: p95 of a frequent search was 372 ms instead of 178 ms in the same measurement. The view checks once per statement that the project belongs to the workspace of the connection, and a trigger refuses new entries with another workspace. The trigger depends on the settings of the connection, not on the user; without a project in the settings (the owner in maintenance or a restore) it does nothing.
- Frequent-term searches across many projects still scanned matches of all tenants in the global V18/V19 trigram indexes before intersecting with `project_id`. V33 replaces them with project-scoped `btree_gin` + `pg_trgm` indexes (`idx_log_entries_project_message_trgm` and `idx_log_entries_project_raw_line_trgm`), built concurrently per partition, and drops the old global trigram indexes once both new ones exist.
- Platform tables (`users`, `notification_settings`, `system_settings`, `workspaces`, `projects`, the two membership tables) have no policy: they are read to find out which project a request may use. `project_members` is the only one of them with a project id.
- The system scope shows the nine tables of all projects. `SystemScopeTest` lists its callers: the source list of the collector, the lookup of an API key, the project of an old message, and locking an account's groups before deletion (`AccountGroupLocks.lockGroupsOf`, which elevates `app.system` only for that query inside the deletion transaction and restores it immediately).

## Known limits

- `project_members`, `workspace_members`, and `users` intentionally have no row-level security policies because they are read before a project scope exists to determine which projects a caller may access. The residual risk is that an application-layer bug in a user or membership handler could read or modify memberships belonging to another workspace or project without the database refusing it. Until dedicated workspace and project member endpoints are added, isolation on these tables relies on application authorization checks and the membership coverage in `TenantIsolationIT`; Task 23's security review revisits this boundary.

Operation and upgrade: `deploy/APP_ROLE.md`.

## Consequences

- Workspaces and projects share physical tables, with tenant keys on tenant-owned rows.
- Every project request needs a membership check, and database enforcement remains a second boundary.
- Log search uses a restricted view to preserve trigram-index use under the measured workload.
- A user may change their username without changing account identity; existing access tokens continue to identify the same account.
- Consumers that display a username must read the `username` claim or profile data rather than treating `sub` as a name.
- A validly signed token with an invalid id subject or without a username claim is unauthenticated.

## Rejected alternatives

- **Schema per workspace:** log tables are daily partitioned; at 1,000 workspaces this creates tens of thousands of tables.
- **Database per workspace:** too expensive for personal workspaces and complicates operations.
- **Keycloak:** its estimated 1.25–2 GB memory cost is disproportionate, existing login code would need removal, and company-managed accounts would need synchronization across two systems.
- **RLS on `log_entries`:** the measured rare-term query was 49.7 ms versus 0.28 ms through the scoped view because RLS prevented use of the trigram index for the non-leakproof `LIKE` condition.
