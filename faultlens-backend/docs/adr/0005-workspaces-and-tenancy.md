# ADR 0005 — Workspaces and tenancy

- Status: accepted
- Date: 2026-12-13
- Plan: P11

## Context

FaultLens needs personal and company workspaces, workspace membership, and project-level access while retaining one shared application database. Project membership determines which projects a user may access. Log search is a hot path where tenant isolation must preserve indexed search performance.

## Decision

Use shared tables with non-null `workspace_id` and/or `project_id` on tenant-owned records. Requests identify a project in `X-FaultLens-Project`; the API checks workspace and project membership, derives the effective roles, and establishes the database tenant context for the transaction. The database also enforces isolation: row-level security applies to smaller tenant tables, and restricted database privileges prevent application code from bypassing the scoped access path.

For `log_entries`, use a restricted `log_entries_scoped` view rather than row-level security. A PostgreSQL 18 measurement on 1 million rows across 50 projects, searching for a rare term, measured 49.7 ms with RLS and 0.28 ms with the view. Under RLS, PostgreSQL did not use the trigram index for the non-leakproof `LIKE` predicate; the view retained indexed search. The application role is to have no direct table access and only the scoped view privileges. This is a measured design decision; the policies, grants, and view are not built yet.

`log_entries` carries `workspace_id` and `project_id` but has no project foreign key in V28, because adding or validating a foreign key on its partitioned parent would scan the partitions; the scoped view and its privileges provide its planned tenant boundary.

Keep account identity in the application using Spring Security rather than introducing Keycloak. JWT `sub` is the decimal user id, and `username` is a separate claim. The stable id prevents a token issued before a username rename from resolving to a later owner of the released name. Existing controller-facing principal names remain the username. Own-account operations and self-management checks use the authenticated id. Tokens from the old username-subject format are rejected and must be renewed through the refresh cookie.

Workspace and project tables, workspace and project memberships, and `workspace_id` / `project_id` columns on the tenant-owned tables have been implemented. So has request-scoped project selection: user requests name their project in `X-FaultLens-Project` and run with the role of the membership, API keys run in the project of their key, and the statistics cache, the live log and in-app notifications are separated by project. Sources, alarm rules, deployments and API keys are created in the project of the request. Every application query and write names its project (P11 / 7). The repositories of project data offer no query without it; `ProjectRepositoryArchitectureTest` checks this and lists the exceptions. Among them is `save()`, which writes the project set on the entity and is meant for new entities and those read through the repository; `ProjectMoveGuard` refuses an entity update whose workspace or project differs from the stored row. SQL through `JdbcTemplate` or `EntityManager` is not covered by either: it relies on review and on `ProjectQueryIsolationIT` until row-level security exists. Alarms are sent only to users with access to the project at that moment. Row-level security, restricted database privileges, and the `log_entries_scoped` view are still planned and are not implemented yet.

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
