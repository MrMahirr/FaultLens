# FaultLens API Contract Specification

This document details the REST API endpoints and real-time WebSocket channels provided by the FaultLens backend application.

- **Base URL:** `http://localhost:3500/api/v1`
- **WebSocket Protocol URL:** `ws://localhost:3500/ws`
- **Swagger Documentation Page:** `http://localhost:3500/swagger-ui/index.html`
- **Machine-readable contract:** [`contracts/openapi.json`](../../contracts/openapi.json) (OpenAPI 3.1, the `/v3/api-docs` document)

### The contract file (P10 / 1.3)

`contracts/openapi.json` is generated from the running API and committed. The frontend generates
its TypeScript types from it (`pnpm gen:api` → `faultlens-frontend/shared/api/schema.d.ts`) and
checks its DTOs against them at compile time (`shared/api/contract.check.ts`).

- Property names are documented as on the wire: swagger-core uses Jackson 2 and does not see the
  Jackson 3 `@JsonNaming`, so `JacksonNamingIntrospector` reads it **per class**, like the real
  mapper. A DTO without it is documented with its Java (camelCase) names, and `DtoNamingTest`
  fails on any `*Dto/*Request/*Response` with a multi-word field and no `@JsonNaming`/`@JsonProperty`.
- `OpenApiContractIT` fails when the API and the committed file differ, and also checks the main
  schemas against the real JSON field names pinned by `ApiContractIT`.
- Controllers return concrete types (`ApiResponse<PagedResponse<LogEntryDto>>`, never
  `ApiResponse<?>`), otherwise the response is published as an untyped object; the IT walks every
  response schema and fails on a shapeless object (one documented exception: the empty OTLP reply).
- **Operation ids** are `<controller><Method>` (`sourceList`, `logGroupEntries`), never numbered.
- **Success status**: handlers that answer 201/202/204 carry `@ResponseStatus`, so the document says
  so (`ResponseStatusTest` enforces it for every `ResponseEntity<Void>` handler).
- **Errors**: every operation has a `default` response, the error envelope
  `{"success": false, "error": {"code", "message", "timestamp"}}` (`ErrorEnvelope`, `ErrorBody`).
- **Credentials** (`securitySchemes`): `bearerAuth` (user JWT) is the default; operations an API-key
  scope covers list `apiKey` (`X-FaultLens-Key` or `Authorization: Bearer flk_…`) with the scope.
  Derived from `ApiKeyScope`; ingest endpoints take an API key only.
- **Project header** (`components/parameters`): operations that need `X-FaultLens-Project` reference
  `Project`, or `ProjectForUsers` (optional in the schema) where an API key may be used instead of a
  user token. Derived from `ProjectPaths`, see *Projects* below.
- The document is OpenAPI 3.1 throughout (schemas included: nullability as a type array).
- After an intended API change:

  ```bash
  cd faultlens-backend
  ./mvnw verify -DskipUTs -pl api -am -Dit.test=OpenApiContractIT -Dcontracts.update=true
  cd ../faultlens-frontend && pnpm gen:api && pnpm typecheck
  ```

  and commit `contracts/openapi.json` with `shared/api/schema.d.ts`. CI fails if either is stale.

### Projects (P11 / 6)

Every request with a user token works in one project, named by its id in a header (the ingest
endpoints take API keys only and refuse users):

```
X-FaultLens-Project: 1
```

| Answer | Reason |
|---|---|
| `400 PROJECT_REQUIRED` | The header is missing or not a positive number |
| `404 PROJECT_NOT_FOUND` | The project does not exist **or** the user has no access to it (same answer) |

- The membership decides the role inside the project: owners and admins of the workspace are `ADMIN`
  in all its projects, others have the role of their project membership. The user's global role does
  not count here; it only counts on the endpoints without a project.
- **No project** (a header is ignored): `/api/v1/auth`, `/api/v1/account`, `/api/v1/workspaces`,
  `/api/v1/projects`, `/api/v1/invitations`, `/api/v1/platform`, `/api/v1/settings`, the actuator and
  the API documentation. (`/api/v1/users` is gone: see Platform below.)
- **API keys** belong to the project they were created in. Requests with a key always work there and
  ignore the header.
- Lists, counts and bulk deletes cover this project only. An id of another project answers exactly
  like one that does not exist, also inside a request body (merge target, the `source_id` of a key,
  the `source_ids` of an alarm rule: `404 SOURCE_NOT_FOUND`).
- The default project of an existing installation has the id `1`.

### Workspaces and projects (P11 / 11, 20, 23)

Workspace **OWNER** and **ADMIN** manage a workspace's settings and projects. A project's own role
(EDITOR, VIEWER) never lets anyone manage it. Deleting, restoring, converting to company, and
transferring ownership of a workspace are for its **OWNER** only (the caller's global role decides
nothing: a platform administrator who is not a member receives `404 WORKSPACE_NOT_FOUND`).

| Endpoint | Does | Success |
|---|---|---|
| `GET /api/v1/workspaces` | The user's live workspaces with the projects they can open | `200` |
| `GET /api/v1/workspaces/deleted` | Soft-deleted workspaces the caller owned that are still within their restore window (`id`, `slug`, `name`, `type`, `deleted_at`, `purge_after`) | `200` |
| `POST /api/v1/workspaces` | Platform administrators only (`403` otherwise: the limits are per workspace, so free creation would bypass them). Creates a company workspace; the caller becomes its OWNER and it starts with the project `default`. Body: `name`, optional `slug` | `201` |
| `PATCH /api/v1/workspaces/{id}` | Renames it or changes its slug. Body: `name` and/or `slug` | `200` |
| `DELETE /api/v1/workspaces/{id}?confirm_name=<name>` | **OWNER only.** Soft-deletes a `COMPANY` workspace (not the default workspace or `PERSONAL` workspaces); the name must be typed back | `204` |
| `POST /api/v1/workspaces/{id}/restore` | **OWNER only** (as recorded at deletion time) within the grace period (`purge_after`). Restores the workspace; sources stay disabled | `200` |
| `POST /api/v1/workspaces/{id}/convert-to-company` | **OWNER only.** Converts a `PERSONAL` workspace to `COMPANY`, once and never back | `200` |
| `POST /api/v1/workspaces/{id}/projects` | Creates a project. Body: `name`, optional `slug` | `201` |
| `GET /api/v1/workspaces/{id}/usage` | Owners and admins (`403` for a member, `404` for a stranger): what the workspace holds against its limits (see *Limits per workspace*) | `200` |
| `PATCH /api/v1/projects/{id}` | Renames a project or changes its slug | `200` |
| `DELETE /api/v1/projects/{id}?confirm_name=<name>` | Deletes a project; the name must be typed back | `204` |

Each workspace of `GET /api/v1/workspaces` has `id`, `slug`, `name`, `type`, `role` (the caller's),
`managed` (the caller's account is a staff account of this workspace), `allow_host_sources` (its sources
may read the server's own resources, see Host sources) and `projects`.

**Slugs** match `^[a-z0-9][a-z0-9-]{2,39}$` and are never one of `api`, `w`, `login`, `register`,
`platform`, `account`, `invite`. Without a `slug` one is made from the name (`Ödeme Servisi` becomes
`odeme-servisi`). Workspace slugs are unique among workspaces, project slugs within their workspace
(a deleted project's slug is free again).

| Answer | Reason |
|---|---|
| `400 INVALID_SLUG` / `400 RESERVED_SLUG` | The slug breaks the rule above / is reserved |
| `400 EMPTY_UPDATE` | A `PATCH` without `name` or `slug` |
| `400 CONFIRMATION_MISMATCH` | `confirm_name` is not the workspace's or project's name (compared after trimming, case sensitive) |
| `409 SLUG_TAKEN` | The slug is in use. `error.suggestion` holds the next free one (`acme-2`) |
| `409 DEFAULT_WORKSPACE_PROTECTED` | The installation's default workspace (id `1`) cannot be deleted |
| `409 PERSONAL_WORKSPACE_PROTECTED` | A `PERSONAL` workspace cannot be deleted here; it is removed with account deletion (or convert it to `COMPANY` first) |
| `409 ALREADY_COMPANY` | `POST /workspaces/{id}/convert-to-company`: the workspace is already `COMPANY` |
| `409 DEFAULT_PROJECT` | The installation's default project (id `1`) cannot be deleted |
| `409 LAST_PROJECT` | The project is the last live one of its workspace |
| `409 CONCURRENT_CHANGE` | `POST /workspaces/{id}/restore`: the workspace row is currently locked by another update/purge batch (retryable) |
| `409 QUOTA_EXCEEDED` | `POST /workspaces/{id}/projects`: the workspace has reached its limit of projects (see *Limits per workspace* below) |
| `403` | A workspace member who can open the workspace/project but lacks the required role |
| `404 WORKSPACE_NOT_FOUND` / `404 PROJECT_NOT_FOUND` | Missing, deleted, expired restore window, **or** not the caller's: the same answer |
| `422 VALIDATION_FAILED` | A blank or over-long (100) name |

**Deleting a workspace is a soft delete (P11 / 23).** In one transaction `deleted_at` and
`purge_after` (default 30 days, `faultlens.workspaces.purge-after-days`) are set, all sources of the
workspace are disabled (and locally running collector streams stopped), pending invitations are
cancelled, cached alarm rules are invalidated, and members' live WebSocket sessions are closed.
Immediately, every member receives `404` on workspace, member, invitation, project, log, source,
and alarm endpoints (never `403`, so existence is not revealed), API keys / HTTP ingest receive
`401 INVALID_API_KEY` identically to an unknown key, and alarm rules/notifications/quotas stop.
Before `purge_after`, the owner recorded at deletion time can list it via `GET /api/v1/workspaces/deleted`
and restore it via `POST /api/v1/workspaces/{id}/restore` (everyone else and requests after
`purge_after` receive `404 WORKSPACE_NOT_FOUND` without locking the workspace; a lock timeout on a
concurrent purge batch answers `409 CONCURRENT_CHANGE`). **Sources remain disabled after restore** until
re-enabled by the owner; cancelled invitations remain cancelled. A soft-deleted workspace does not
block sole-owner account deletion (`409 SOLE_OWNER`). After `purge_after`, the hourly
`WorkspacePurgeJob` permanently deletes all rows in chunks (default 10,000), closes staff accounts
exclusive to the purged company via `AccountDeletionService`, preserves `users.joined_by_invitation`
so previously invited open accounts stay unmanaged by the default workspace after purge, purges
expired soft-deleted projects in live workspaces (never the default project, id `1`), and removes
old unaccepted expired/cancelled invitations (never accepted invitations of open accounts).

**Workspace members and staff accounts (P11 / 18, 23).** Workspace owners and admins list members
(`GET /api/v1/workspaces/{id}/members`), create staff accounts in `COMPANY` workspaces
(`POST /api/v1/workspaces/{id}/staff`, `201`), update roles (`PATCH /api/v1/workspaces/{id}/members/{userId}`),
remove members (`DELETE /api/v1/workspaces/{id}/members/{userId}`, closing managed staff accounts),
and reset managed staff passwords (`POST /api/v1/workspaces/{id}/members/{userId}/reset-password`, `204`).
`WorkspaceMemberResponse` returns `user_id`, `username`, `email`, `pending_email` (nullable, reported
only for accounts managed by this workspace), `role`, `managed`, `must_change_password`, `joined_at`,
and `project_roles`. Creating a staff account with an optional `email` leaves `users.email` as `null`,
stores the normalized address in `pending_email`, and sends an `EMAIL_CHANGE` confirmation link after
commit when SMTP is configured and the daily invitation mail budget allows (shared with workspace
invitations: 50 per workspace and day, 5 per address and day, counted together or not at all,
separate from an address's registration and password-reset mail caps; skipped silently when over the
limit). Creating staff never returns `409 EMAIL_TAKEN` and returns the exact same shape whether or
not the address is already registered; confirming the link verifies and activates the address on the
staff account without displacing any existing activated holder (`409 EMAIL_TAKEN` at confirmation).

**Deleting a project is a soft delete.** In one transaction the project gets `deleted_at`, its sources
are disabled, its API keys revoked and its alarm rules disabled; its users' sessions are closed and
their live logs stop. The project then disappears from `GET /workspaces`, answers `404
PROJECT_NOT_FOUND` for everyone and cannot be selected with `X-FaultLens-Project`. The rows stay until
`WorkspacePurgeJob` removes them after the grace period. See ADR 0005.

### Platform (P11 / 11)

The installation's own settings and every user account are for **platform administrators** only: an
account whose global role is `ADMIN` (the token carries `ROLE_PLATFORM_ADMIN` besides it). Everyone
else gets `403`. These endpoints take no project.

| Endpoint | Does |
|---|---|
| `GET /api/v1/platform/settings`, `PUT /api/v1/platform/settings` | Retention, default engine, default language, and the limits per workspace type (`quotas.personal` / `quotas.company`: `daily_lines`, `projects`, `members`, `sources`; a missing group or value keeps the stored one, each is at least 1) |
| `GET/POST /api/v1/platform/users`, `DELETE /api/v1/platform/users/{id}` | List, create, delete accounts |
| `PUT /api/v1/platform/users/{id}/role`, `POST /api/v1/platform/users/{id}/reset-password` | Change a global role, reset a password |

Deleting an account that is the only OWNER of a workspace answers `409 SOLE_OWNER` with the workspace
names in `error.details` (an array of strings); hand the workspace over first.

**Super owners (P11 / 22).** An account with a row in `platform_owners` (granted only with
`deploy/super-owner.sh`) is changed by nobody else: changing its role, resetting its password and
deleting it answer `403 SUPER_OWNER_PROTECTED` and change nothing. The same code answers its own
deletion (`POST /api/v1/account/delete` and the confirmation link; the right has to be revoked first,
a mailed link stays valid), a workspace owner's reset of its password or removal of the
account (`POST|DELETE /api/v1/workspaces/{id}/members/{userId}`), changing or removing it as an OWNER
of a workspace, and `POST /api/v1/workspaces/{id}/transfer-ownership` to it. As a plain member or admin
of somebody else's workspace it can still be changed or removed there by that workspace's owner.

**Limits per workspace (P11 / 22).** A workspace may have only as many projects, members and sources
as the limits of its type (`PERSONAL` or `COMPANY`) in the platform settings. A changed limit counts
at once. At the limit these answer `409 QUOTA_EXCEEDED`, with a message that names the kind and the
limit ("This workspace has reached its limit of 3 projects"), and write nothing:

| Endpoint | What counts |
|---|---|
| `POST /api/v1/workspaces/{id}/projects` | Live projects of the workspace |
| `POST /api/v1/workspaces/{id}/staff`, `POST /api/v1/workspaces/{id}/invitations`, and the resend of an invitation that had expired | Members plus open, unexpired invitations (an invitation has reserved its place) |
| `POST /api/v1/invitations/accept` and `/register` | Members only; accepting again as a member still succeeds |
| `POST /api/v1/sources` | All sources of the workspace in live projects, enabled or not |

A workspace that is over a lowered limit keeps everything and only cannot add. A workspace owned by a
super owner has no limits, and is limited again once the ownership moves on. Not limited, because the
operator does it: platform user creation, `POST /api/v1/workspaces` with its first project, the
personal workspace made at registration. `409 QUOTA_EXCEEDED` is therefore also among the general
error codes of these endpoints.

`GET /api/v1/workspaces/{id}/usage` answers, for owners and admins:

```json
{ "data": { "unlimited": false, "resets_at": "2026-12-21T00:00:00Z",
            "daily_lines": { "used": 80000, "limit": 100000 },
            "projects": { "used": 2, "limit": 3 },
            "members": { "used": 4, "limit": 5 },
            "sources": { "used": 1, "limit": 5 } } }
```

`daily_lines` counts every started 4 KB (4,096 UTF-8 bytes) of each log event — the longer of
`raw_line` and `message`, plus all label keys and values, at least 1 line per event — because the
quota protects the shared disk from oversized events. `members.used` is the number the limit for
invitations is held against (members plus open, unexpired invitations). `daily_lines.used` is `null`
while the counter cannot be read; every `limit` is `null` and `unlimited` is `true` for a super
owner's workspace. `resets_at` is the next UTC midnight.

**Notices.** When a workspace has used 80 % and when it has used up 100 % of its daily lines, its live
owners and admins are told once per UTC day and threshold: by e-mail (verified addresses only, in the
person's language, nothing when mail is not configured) and in their open dashboards. A request that is
refused because its batch does not fit counts as full, although something is left. A workspace that goes
from below 80 % to full gets only the full notice. Super owners' workspaces get none.
The in-app notice reaches only the dashboards open on the instance that sent the notice (there is no bus between
instances); the e-mail is the reliable way. A person who never chose a language is told in the installation's
default one.

`GET /api/v1/settings/language` (any signed-in user) returns only `{ "language": "tr" }`, the
installation's default language. The old `/api/v1/users` and `/api/v1/settings/system` are removed.

---

## 1. Authentication Endpoints (`/api/v1/auth`)

`/login`, `/refresh`, `/config`, `/register`, `/verify-email`, `/resend-verification`, `/forgot-password`, `/reset-password` and `/email/confirm` are public; `/profile`, `/password` and `/email/verification` require a bearer token.

> **Initial admin account.** On first start the backend creates `admin` with the password from
> `ADMIN_INITIAL_PASSWORD`, or generates one and prints it **once** in the backend log. An admin
> still using a well-known default (the old `admin123` / V6 seed) is reset the same way on startup.
> Either way the admin must change the password at first login (see *Password change required*).

### A. Login User
- **Method:** `POST`
- **Path:** `/api/v1/auth/login`
- **Request Body (`application/json`):**
  ```json
  {
    "username": "admin",
    "password": "<password>"
  }
  ```
  `username` accepts either a username or an e-mail address (case-insensitive; identifiers containing `@` resolve by e-mail first, then fall back to username).
- **Response (`200 OK`):**
  ```json
  {
    "success": true,
    "data": {
      "token": "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJhZG1pbiIs...",
      "expires_at": "2026-05-26T12:22:00.089Z",
      "must_change_password": false
    },
    "message": "OK",
    "timestamp": "2026-05-25T15:30:00.000Z"
  }
  ```
- **Error Codes:** `401 AUTH_FAILED` (invalid identifier/password, unknown account, passwordless external-identity account, an in-flight login whose password changed during verification without counting as a failed attempt, **or a self-registered account that is not verified yet — even with the right password**; same response and BCrypt verification work for all of them. See *Registration* below for why there is no `EMAIL_NOT_VERIFIED`), `429 LOGIN_LOCKED` with `Retry-After` (after 5 failed attempts on the same resolved account across username/e-mail, or on the same unknown identifier).
- **Password change required:** when `must_change_password` is `true`, the token only allows
  `PUT /auth/password`, `GET /auth/profile` and `POST /auth/refresh`. Every other endpoint answers
  `403` with error code `PASSWORD_CHANGE_REQUIRED`, and the WebSocket handshake is refused (`403`).

### B. Refresh Token
- **Method:** `POST`
- **Path:** `/api/v1/auth/refresh`
- **Headers:** `Authorization: Bearer <JWT_TOKEN>`
- **Response (`200 OK`):**
  ```json
  {
    "success": true,
    "data": {
      "token": "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJhZG1pbiIs...",
      "expires_at": "2026-05-27T12:22:00.000Z"
    },
    "message": "OK",
    "timestamp": "2026-05-25T15:31:00.000Z"
  }
  ```

### C. Change Password
- **Method:** `PUT`
- **Path:** `/api/v1/auth/password`
- **Headers:** `Authorization: Bearer <JWT_TOKEN>`
- **Request Body:** `{ "current_password": "...", "new_password": "..." }` (`new_password`: 8-128 characters, must differ from the current one)
- **Response (`200 OK`):** a fresh token (same shape as login) with `must_change_password: false`. Clients should replace their stored token.
- **Error Codes:** `400 INVALID_CURRENT_PASSWORD` (counts toward the same account lockout as sign-in: `429 LOGIN_LOCKED` once locked), `400 PASSWORD_REUSED`, `422 VALIDATION_FAILED`, `503 SERVICE_UNAVAILABLE`. A wrong current password is deliberately **not** `401`, so clients do not treat it as a logged-out session.
- **Side effects (P11 / 14, 17, 23):** every open `PASSWORD_RESET` and `ACCOUNT_DELETE` token of the user is burned, any pending e-mail change (except on the first forced password change of a new staff account that never had a confirmed address) and any foreign linked Google identity (whose stored e-mail differs from `users.email`) are dropped via `AccountRecovery`, and all other refresh tokens are revoked **fail-closed**: if Redis cannot revoke them the change rolls back and the answer is `503 SERVICE_UNAVAILABLE`. Admin and workspace staff password resets (`POST /platform/users/{id}/reset-password`, `POST /workspaces/{id}/members/{userId}/reset-password`) and `POST /auth/sessions/revoke-all` drop pending e-mail changes and foreign linked identities and revoke sessions fail-closed the same way (while never removing the last login method of a passwordless unverified account). Revocation bumps a per-user session epoch in Redis that refresh tokens and OAuth link intents carry, so a `/auth/refresh`, an in-flight `/auth/login`, or an in-flight Google link callback racing a recovery cannot leave a live session or linked identity behind.

### C2. Profile update & e-mail change (P11 / 14, 17, 23)
- **Method / Path:** `PUT /api/v1/auth/profile` `{ username?, email?, current_password?, locale? }` (`current_password`: max 256).
- **E-mail addresses are ASCII-only and stored trimmed and lower-cased** (`EmailPolicy`, used by register, resend, forgot-password, profile update, staff creation and admin user creation): any non-ASCII character answers `400 INVALID_EMAIL` (so `victim@gmaİl.com` can never pass for `victim@gmail.com`). A case-only edit is the same address: no password, stays verified, stored normalized. V38 normalizes existing ASCII addresses.
- **Changing the e-mail address requires a local password (`409 PASSWORD_REQUIRED` for passwordless accounts) and `current_password`.** Missing: `400 CURRENT_PASSWORD_REQUIRED`; wrong: `400 INVALID_CURRENT_PASSWORD` and the attempt counts toward the sign-in lockout (`429 LOGIN_LOCKED` once locked). The password is not needed when the e-mail is unchanged.
- **Rate limits run before the `EMAIL_TAKEN` lookup:** per-account (5/hour), per-IP (10/hour), and per-target-address (3/hour + 10/day) limits are checked before querying whether the address is taken, so registered and unregistered addresses spend the same budgets and both answer `429 RATE_LIMITED` (with `Retry-After`) once exhausted.
- **Pending confirmation:** an e-mail change stores the requested address in `pending_email` (`email_pending` on `GET /auth/profile`), leaves `email` and `email_verified` untouched until confirmed via `POST /api/v1/auth/email/change/confirm`, mails a 24-hour single-use `EMAIL_CHANGE` link to the new address, and (when the account already has a current address) notifies the old address with a one-click `EMAIL_CHANGE_CANCEL` link (`POST /api/v1/auth/email/change/cancel`; previewable without consuming via `POST /api/v1/auth/email/change/preview`).
- **Renaming:** enforces `UsernamePolicy` and checks both existing accounts and Redis username reservations (`409 USERNAME_TAKEN`).

### D. Registration (P11 / 13–14)

`POST /register`, `/verify-email`, and `/resend-verification` answer `403 REGISTRATION_DISABLED` while `REGISTRATION_ENABLED=false` **or** `SMTP_HOST` is empty.

- `GET /api/v1/auth/config` -> `{ "registration_enabled": bool, "google_enabled": bool, "password_reset_enabled": bool, "workspace_restore_days": int }`. `registration_enabled` needs `REGISTRATION_ENABLED=true` **and** `SMTP_HOST`; `password_reset_enabled` needs `PASSWORD_RESET_ENABLED=true` **and** `SMTP_HOST`; `workspace_restore_days` exposes the read-only restore grace period from `faultlens.workspaces.purge-after-days` (default `30`). A startup `WARN` is logged when `SMTP_HOST` is empty, and (outside the `dev`/`local`/`test` profiles) when `APP_URL` is unset or points to localhost while SMTP is configured (links in mails would be unusable).
- `POST /api/v1/auth/register` `{ username, email, password, account_type: PERSONAL|COMPANY, workspace_name?, locale?: tr|en }` -> **always `202`** `{ "status": "VERIFICATION_SENT" }`, whether the e-mail is new, belongs to a pending account (that account is deleted and replaced) or to an activated account (that address gets an "already registered" mail instead). A taken or reserved username is `409 USERNAME_TAKEN`; `400 PASSWORD_TOO_SHORT|PASSWORD_TOO_LONG` (8 characters, 72 UTF-8 bytes), `400 INVALID_USERNAME|RESERVED_USERNAME`. `429 RATE_LIMITED` + `Retry-After`: 10 registrations/hour per client IP (IPv6 per /64) and 3 mails/hour + 10/day per e-mail address.
- `POST /api/v1/auth/verify-email` `{ token, password }` (the password chosen at registration) -> `200` token response + refresh cookie; creates the workspace (`OWNER`) and the `Genel` project in one transaction. `400 TOKEN_EXPIRED | INVALID_TOKEN | ALREADY_VERIFIED`; `400 VERIFICATION_FAILED` for a wrong password (the token is kept; **5 wrong passwords burn that token**, the answer is then `INVALID_TOKEN` and a new link is needed). This limiter is keyed by the token, never shared with the sign-in lockout.
- `POST /api/v1/auth/resend-verification` `{ email }` -> always `202`, same body for unknown, activated and pending addresses.

### E. Password Reset (P11 / 14)

Both endpoints answer `403 PASSWORD_RESET_DISABLED` unless `PASSWORD_RESET_ENABLED=true` **and** `SMTP_HOST` is set (dev compose defaults the flag to `true`, prod compose and `application.yml` to `false`). All account lifecycle e-mails are dispatched asynchronously after transaction commit on a bounded executor (overflow drops + increments `faultlens.mail.dropped`, never blocking the request).

- `POST /api/v1/auth/forgot-password` `{ email }` -> **always `202`** `{ "status": "RESET_EMAIL_SENT" }`. Rate limits: 10 requests/hour per client IP (IPv6 per `/64`) and the shared 3/hour + 10/day per-address mail cap (HMAC-keyed in Redis). Only activated, **e-mail-verified** (`email_verified_at IS NOT NULL`), password-bearing accounts NOT managed by a company workspace receive a single-use `PASSWORD_RESET` token (30-minute TTL, carried in `#token=...`). Unknown, unverified, passwordless (Google-only) and company-managed accounts receive no e-mail (company admins reset managed staff passwords). Existing accounts (including the seeded `admin@faultlens.com`) have no verified address until they confirm it (section F). The request does the same read-only lookup on every branch and commits nothing; for an eligible account an event carrying only the user id is published after commit and the **asynchronous worker** issues the token (invalidating older ones) and sends the mail, so response time does not distinguish the branches.
- `POST /api/v1/auth/reset-password` `{ token (max 256), new_password (max 256) }` -> `200` `{ "status": "PASSWORD_RESET" }`. Does **not** sign the user in (clears any existing refresh cookie; callers redirect to `/login`). Enforces `PasswordPolicy` (8 characters, max 72 UTF-8 bytes), re-checks eligibility (including a verified e-mail), consumes the token atomically, updates the password, burns the user's other open reset and deletion tokens, drops any pending e-mail change and foreign linked Google identities (`AccountRecovery`), revokes **all** refresh tokens **fail-closed** (Redis failure rolls the change back: `503 SERVICE_UNAVAILABLE`, password unchanged, link still valid), clears login lockout and queues an asynchronous "password changed" notification (other devices are signed out; access tokens may stay valid for up to 15 minutes). `400 TOKEN_EXPIRED | INVALID_TOKEN | PASSWORD_TOO_SHORT | PASSWORD_TOO_LONG`; up to 5 failed attempts per token burn the link (`INVALID_TOKEN`; the burn is committed outside the rolled-back transaction), plus 30 attempts/hour per client IP (`429 RATE_LIMITED`).

### F. E-mail confirmation of activated accounts (P11 / 14)

Lets an already-activated account prove ownership of its address (a prerequisite of self-service reset). Uses its own token type `EMAIL_CONFIRM` (V37, 24 h, single use) so it can never be confused with the sign-up `EMAIL_VERIFY` token, which activates an account and provisions a workspace.

- `POST /api/v1/auth/email/verification` (bearer token, no body) -> `202` `{ "status": "CONFIRMATION_SENT" }`; mails a link `APP_URL/confirm-email#token=...` to the **current** address, asynchronously. `403 EMAIL_VERIFICATION_DISABLED` (no SMTP), `400 ALREADY_VERIFIED | EMAIL_REQUIRED`, `429 RATE_LIMITED` (10/hour per client IP, shared 3/hour + 10/day per address).
- `POST /api/v1/auth/email/confirm` `{ token (max 256) }` -> `200` `{ "status": "EMAIL_CONFIRMED" }`. Works signed in or not and **never signs anyone in**; sets `email_verified_at`. `400 TOKEN_EXPIRED | INVALID_TOKEN | ALREADY_VERIFIED`. The link is bound to the address it was mailed to (keyed hash in `auth_tokens.bound_hash`, V38): if the account's address is no longer that one the answer is `INVALID_TOKEN`. Changing the e-mail also burns open confirmation tokens, and `PUT /auth/profile` takes a row lock so a stale snapshot cannot write an older address back.

**Lifetime.** A pending account lives exactly `created_at + 48h`; resends do not extend it and the new token expires at `min(issue + 24h, created_at + 48h)`. Past that instant the account is treated as non-existent everywhere (and deleted on touch); the hourly cleanup job is only garbage collection. The username reservation made on the "already registered" path ends at the same instant, so the moment a name frees up does not tell the two paths apart.

**Why sign-in of an unverified account is `401`, not `403 EMAIL_NOT_VERIFIED`.** An earlier plan returned `403 EMAIL_NOT_VERIFIED` once the password was right. Registering `(u, e, p)` and then signing in as `(u, p)` would then reveal whether `e` was an activated account (`401`: `u` was never created) or new (`403`). Every failed sign-in is therefore `401 AUTH_FAILED` and the sign-in form shows a neutral hint (verify the link in your e-mail / resend it).

---

## 1b. API Keys (`/api/v1/api-keys`)

Scoped service tokens for CI and integrations (P10 / 1.1). Management endpoints are **ADMIN only**
(user JWT); an API key can never call them.

| Method | Path | Description |
|---|---|---|
| `GET` | `/api/v1/api-keys` | All keys, newest first (masked `display_key`, never the token) |
| `POST` | `/api/v1/api-keys` | `{ name, scopes: [...], expires_in_days? }` → `201 { key, token }` — `token` is shown **only here** |
| `DELETE` | `/api/v1/api-keys/{id}` | Revoke (idempotent, `204`); the row is kept for auditing |

**Token format:** `flk_<8-char prefix>_<32-char secret>`; only its SHA-256 is stored.
**Sending a key:** `Authorization: Bearer flk_…` or `X-FaultLens-Key: flk_…`.

**Scopes** — a key may call *only* these endpoints; anything else is `403 API_KEY_SCOPE`:

| Scope | Allows |
|---|---|
| `deployments:write` | `POST /api/v1/deployments` |
| `logs:ingest` | `POST /api/v1/ingest/**`, `POST /v1/logs` (HTTP / OTLP ingest, see 3b); needs `source_id` (an HTTP source) at creation |
| `logs:read` | `GET /api/v1/logs`, `GET /api/v1/logs/**` |
| `alarms:read` | `GET /api/v1/alarms`, `GET /api/v1/alarms/**` |

**Errors:** unknown / revoked / expired key → `401 INVALID_API_KEY`; outside its scopes → `403 API_KEY_SCOPE`;
over the per-key limit (default 600 requests/minute, `faultlens.api-keys.rate-limit-per-minute`) →
`429 RATE_LIMITED` with `Retry-After`; unknown scope at creation → `400 INVALID_SCOPE`.

---

## 2. Log Source Management (`/api/v1/sources`)

All source endpoints require **ADMIN** or **USER** authentication.

### A. Get All Sources
- **Method:** `GET`
- **Path:** `/api/v1/sources`
- **Response (`200 OK`):**
  ```json
  {
    "success": true,
    "data": [
      {
        "id": 1,
        "name": "Local Server Logs",
        "type": "SSH",
        "config": "{\"host\":\"localhost\",\"port\":\"22\",\"username\":\"admin\"}",
        "enabled": true,
        "created_at": "2026-05-25T15:00:00Z",
        "last_seen_at": "2026-05-25T15:35:00Z"
      }
    ],
    "message": "OK",
    "timestamp": "2026-05-25T15:35:00.000Z"
  }
  ```

### B. Create Source
- **Method:** `POST`
- **Path:** `/api/v1/sources`
- **Request Body (`application/json`):**
  ```json
  {
    "name": "Production Docker Engine",
    "type": "DOCKER",
    "config": "{\"dockerHost\":\"tcp://10.0.0.5:2375\"}",
    "enabled": true
  }
  ```
- **Response (`201 Created`):**
  ```json
  {
    "success": true,
    "data": {
      "id": 2,
      "name": "Production Docker Engine",
      "type": "DOCKER",
      "config": "{\"dockerHost\":\"tcp://10.0.0.5:2375\"}",
      "enabled": true,
      "created_at": "2026-05-25T15:40:00Z"
    },
    "message": "OK",
    "timestamp": "2026-05-25T15:40:00.000Z"
  }
  ```

### C. Update Source
- **Method:** `PUT`
- **Path:** `/api/v1/sources/{id}`
- **Request Body (`application/json`):**
  ```json
  {
    "name": "Production Docker Engine Updated",
    "config": "{\"dockerHost\":\"tcp://10.0.0.5:2376\"}",
    "enabled": false
  }
  ```
- **Response (`200 OK`):**
  ```json
  {
    "success": true,
    "data": {
      "id": 2,
      "name": "Production Docker Engine Updated",
      "type": "DOCKER",
      "config": "{\"dockerHost\":\"tcp://10.0.0.5:2376\"}",
      "enabled": false,
      "created_at": "2026-05-25T15:40:00Z"
    },
    "message": "OK",
    "timestamp": "2026-05-25T15:41:00.000Z"
  }
  ```

### D. Delete Source
- **Method:** `DELETE`
- **Path:** `/api/v1/sources/{id}`
- **Response (`204 No Content`):** Empty body.

### Host sources (P11 / 21)

`DOCKER`, `LOCAL_FILE` and `KUBERNETES` read with the server's own access: its files, its Docker
daemon, the cluster its own credentials open. Only a workspace with `allow_host_sources` may have them
(see `GET /api/v1/workspaces`). It is on for the default workspace and off for every workspace created
later; only the operator changes it, in the database (`UPDATE workspaces SET allow_host_sources = true
WHERE slug = '...'`).

- Without it, create, update, enable and both connection tests answer `403 SOURCE_TYPE_NOT_ALLOWED`,
  before the config is looked at. Listing, disabling and deleting keep working, and an update may turn
  the source into another type.
- The collector follows the permission at its next reconcile (15 s): it stops a running source and sets
  its status to `ERROR` with `last_error` `SOURCE_TYPE_NOT_ALLOWED: …`. The source starts again by itself
  once the workspace has the permission.
- SSH sources are for everybody, but reach private addresses only with this permission (see below).
- Enabling checks a source like saving it does, so an SSH target or a file path that is no longer
  allowed answers `400` instead of failing later.
- Create, update and enable validate first and write afterwards. If somebody else changed the source in
  between, so that what would be stored is not what was validated, update and enable answer
  `409 SOURCE_CHANGED` and change nothing; load the source again and retry.

### E. Test Source Connection
- **Methods & Paths:**
  - `POST /api/v1/sources/{id}/test` (optional `LogSourceUpdateRequest` body to test edits while restoring stored masked secrets)
  - `POST /api/v1/sources/test-config` (`LogSourceCreateRequest` body)
- **Response (`200 OK`):**
  ```json
  {
    "success": true,
    "data": {
      "connected": true,
      "host_key_fingerprint": "SHA256:...",
      "host_key_type": "ssh-ed25519"
    },
    "message": "OK",
    "timestamp": "2026-05-25T15:42:00.000Z"
  }
  ```
- **SSH sources:**
  - Config accepts `host`, optional `port` (default `22`), `username`, `privateKey` (PEM/OpenSSH key content, ed25519/RSA/ECDSA) + optional `passphrase` or `password`, `hostKeyFingerprint` (OpenSSH `SHA256:<base64>`, required on create/update), and `mode` (`file` with safe absolute `logFilePath`, or `docker` with `containerId` matching `^[a-zA-Z0-9][a-zA-Z0-9_.-]{0,127}$`). `privateKeyPath` is rejected (`400`).
  - Testing an SSH config without `hostKeyFingerprint` probes the server host key without authenticating and returns `connected: false`, `error_code: "HOST_KEY_UNVERIFIED"`, `host_key_fingerprint`, and `host_key_type`. On mismatch, returns `connected: false`, `error_code: "HOST_KEY_MISMATCH"`, and the server's actual fingerprint/key type.
  - `privateKey`, `passphrase`, and `password` are masked as `••••••••` in API responses; sending `••••••••` back on update or `POST /{id}/test` preserves the stored secret **only** for top-level secret fields and **only** when `type`, `host`, `port`, `username`, and `hostKeyFingerprint` are unchanged (otherwise `400 SSH_CREDENTIALS_REQUIRED`). Masked placeholders (`••••••••`) inside nested objects or arrays are never restored and are refused (`400 SSH_CREDENTIALS_REQUIRED`); those secrets must be re-entered.
  - Private/internal target addresses (loopback, link-local including `169.254.169.254`, RFC 1918, CGNAT `100.64.0.0/10`, multicast, unspecified, every IPv6 address outside `2000::/3`, Teredo, IPv6 forms that carry such an IPv4 address, and names resolving to them) and names that cannot be resolved are rejected (`400 SSH_TARGET_NOT_ALLOWED`) on create, update, enable and both tests, unless **both** `SSH_ALLOW_PRIVATE_TARGETS=true` is set for the installation and the workspace has `allow_host_sources`. The message is the same for every reason, so it does not tell which internal names exist; the server log has the reason. A running source whose host cannot be resolved for a moment reports `SSH_CONNECTION_FAILED` in its health and is retried; one whose host now resolves to such an address reports `SSH_TARGET_NOT_ALLOWED` and stays halted.
  - `POST /api/v1/sources/test-config` and `POST /api/v1/sources/{id}/test` are rate-limited per user and project (`429 RATE_LIMITED` with `Retry-After`).
  - **Secrets at rest (P11 / 22A):**
    - Secret keys in `log_sources.config` (`password`, `privateKey`, `passphrase`, and any other key matched by `SourceConfigSecrets.isSecretKey`, including nested objects and arrays) and webhook URLs in `notification_settings` (`slack_webhook`, `webhook_url`) are encrypted with AES-256-GCM before storage. On create, update, enable, and test, any secret key holding a non-text, non-null scalar (number or boolean, inside objects or arrays) is rejected (`400 INVALID_SOURCE_CONFIG`); legacy non-text scalars already stored in the database are encrypted as their JSON text and decrypt back as strings.
    - **AAD binding:** `log_source:<projectId>:<fieldPath>` (dotted keys and bracketed array indices, e.g. `password`, `auth.token`, `hosts[0].password`, `tokens[0]`) and `notification_settings:<userId>:<column>`. Known limit: `log_sources` AAD binds project + JSON path (not `source_id` or `host`), so same-project ciphertext copies at the same path by someone with direct DB write access are not detected by AAD alone.
    - **Startup key rule:** `SECRETS_ENCRYPTION_KEY` (base64, 32 bytes) is **mandatory by default** (including with no active Spring profile, as in production). The fixed dev fallback key (`dev`) is allowed **only** when one of the `dev`, `local`, or `test` Spring profiles is active (with a `WARN`). Invalid keys fail startup in every profile; outside `dev`/`local`/`test`, the dev key is also rejected in `SECRETS_ENCRYPTION_OLD_KEYS` unless placed under key id `dev` (dev-key recovery path, logs `WARN`).
    - **Key rotation & rollout:** Never reuse a key id with a different key. With multiple instances, first deploy the new key in `SECRETS_ENCRYPTION_OLD_KEYS` on all instances, then switch `SECRETS_ENCRYPTION_KEY`/`SECRETS_ENCRYPTION_KEY_ID` to the new key and move the previous key into `SECRETS_ENCRYPTION_OLD_KEYS`; keep old keys until `SecretReencryptionJob` completes without errors and logs `updated=0 skipped=0` on restart across all instances (any permanently unreadable row can be cleared or replaced first). To recover rows written under the dev key, set a real current key and `SECRETS_ENCRYPTION_OLD_KEYS="dev:$(printf 'faultlens-dev-only-secrets-key!!' | base64)"`, let startup re-encryption finish with `0` remaining, and then remove `dev:...`. Upgrading from a pre-22A release requires a **stop-the-world deploy** (stop all old instances before starting the new release, because `SecretReencryptionJob` runs only at startup).
    - **Unreadable secrets:** If a source's stored credentials cannot be decrypted, the collector does not start it and reports `SECRET_UNREADABLE` in its health (`last_error`), while other sources continue undisturbed; listing, disabling (preserving stored ciphertext byte-identically), deleting, and replacing credentials still work.
    - **Notification settings (`/api/v1/settings/notifications`):** `GET` and `PUT` return `NotificationSettingsResponse` including `email_verified`, `slack_webhook_unreadable`, and `webhook_url_unreadable`. When a stored webhook cannot be decrypted, its URL is returned as `null` alongside `*_unreadable: true`. On `PUT /api/v1/settings/notifications`, `null` (or omitting the field) keeps the stored value unchanged (preserving both readable URLs and unreadable ciphertexts byte-identically); an explicit empty string `""` clears the stored value (readable or unreadable) and resets `*_unreadable` to `false`; supplying a new non-blank valid URL replaces the stored value and clears `*_unreadable`.
    - **Verified e-mail required for alarm and test e-mails (P11 / 23 — upgrade note):** Alarm e-mails are delivered only to recipients whose profile address is verified (`users.email_verified_at IS NOT NULL`, exposed as `email_verified` on `NotificationSettingsResponse`); other channels (Slack, webhook, in-app) of the same user keep working. `POST /api/v1/settings/notifications/test/email` refuses an unverified address with `400 EMAIL_NOT_VERIFIED`. **Upgrade note:** existing installations whose administrators never confirmed their address stop receiving alarm e-mails until they confirm it via `POST /api/v1/auth/email/verification` and `/api/v1/auth/email/confirm`; the backend logs a `WARN` with the skipped count (without addresses) at most once per project and hour.
    - **Notification test rate limit (`/api/v1/settings/notifications/test/*`):** All test endpoints (`slack`, `email`, `webhook`, `push`) share a per-user limit of 10 requests per hour (`faultlens.notifications.test-rate-limit-per-hour`), answering `429 RATE_LIMITED` with `Retry-After` (fails open if Redis is unavailable). Outbound webhook and Slack calls enforce a 5 s connect timeout, 10 s total deadline, status-line-only reading (no body draining), single-resolution public-IP DNS verification, and no redirects/proxies/cookies/connection reuse.

---

## 3. Log Ingestion & Query APIs (`/api/v1/logs`)

Requires authentication.

### A. Query Log Entries
- **Method:** `GET`
- **Path:** `/api/v1/logs`
- **Query Parameters:**
  - `page` (int, default: 0)
  - `size` (int, default: 20)
  - `severity` (string list, e.g. `ERROR,CRITICAL`, optional)
  - `startTime` (ISO-8601 string, optional)
  - `endTime` (ISO-8601 string, optional)
- **Response (`200 OK`):**
  ```json
  {
    "success": true,
    "data": {
      "content": [
        {
          "id": 125,
          "source_id": 1,
          "group_id": 12,
          "severity": "ERROR",
          "message": "java.lang.NullPointerException: Cannot invoke \"String.toLowerCase()\"...",
          "timestamp": "2026-05-25T15:30:00Z",
          "parsed_message": "Cannot invoke \"String.toLowerCase()\"...",
          "stack_trace": "java.lang.NullPointerException: ...",
          "service_name": "auth-service"
        }
      ],
      "page_number": 0,
      "page_size": 20,
      "total_elements": 1,
      "total_pages": 1,
      "last": true
    },
    "message": "OK",
    "timestamp": "2026-05-25T15:42:00.000Z"
  }
  ```

### B. Query Log Groups (Templates)
- **Method:** `GET`
- **Path:** `/api/v1/logs/groups`
- **Query Parameters:**
  - `page` (int, default: 0)
  - `size` (int, default: 50, max 1000)
  - `severity` (string, e.g. `ERROR`, optional)
  - `status` (`UNRESOLVED`, `RESOLVED`, `IGNORED`; repeat or comma-separate; default
    `UNRESOLVED,RESOLVED` — ignored groups are left out unless asked for)
- **Response (`200 OK`):** Returns standard `PagedResponse<LogGroupDto>`, most recently seen first.
  Besides counts and timestamps each group carries its lifecycle (P10 / 2.1, ADR 0004): `status`,
  `resolved_at`, `resolved_by`, `ignore_until`, `regressed_at`, `regression_count`.

### B2. Log Group Lifecycle
- `GET /api/v1/logs/groups/{id}` → `LogGroupDto` (404 `GROUP_NOT_FOUND`).
- `PATCH /api/v1/logs/groups/{id}` (EDITOR or ADMIN) — resolve, ignore or reopen:
  ```json
  { "status": "IGNORED", "ignore_until": "2026-11-09T12:00:00Z" }
  ```
  `ignore_until` only with `IGNORED`, in the future (else 400 `INVALID_GROUP_STATUS`); omitted =
  ignored until reopened. 409 `GROUP_STATUS_UNCHANGED` when the group already has that status
  (except IGNORED, which takes a new period), 409 `GROUP_STATUS_CONFLICT` when it changed
  meanwhile (e.g. a regression reopened it). Returns the updated `LogGroupDto`.
- `GET /api/v1/logs/groups/{id}/events` → the newest 200 timeline entries, newest first:
  `{ id, type, actor, from_status, ignore_until, regression_count, created_at }` with `type` one of
  `CREATED`, `RESOLVED`, `IGNORED`, `REOPENED`, `REGRESSED`, `UNIGNORED`; `actor` is null for
  system transitions.
- `GET /api/v1/logs/groups` also takes `assignee` (username); merged groups are never listed.
- Collaboration (P10 / 2.2; EDITOR or ADMIN unless noted):
  - `PUT /api/v1/logs/groups/{id}/assignee` `{ "assignee": "alice" }` (null unassigns; 400
    `UNKNOWN_USER` unless the user has access to the project, 409 `GROUP_ASSIGNEE_UNCHANGED`). The
    assignee is notified in-app.
  - `GET /api/v1/logs/groups/assignees` → `[{ "username": … }]`, the users with access to the project.
  - `GET|POST /api/v1/logs/groups/{id}/comments` (`{ "body": … }`, plain text ≤ 10 000; POST → 201),
    `PUT|DELETE /api/v1/logs/groups/{id}/comments/{commentId}` (edit: author only; delete: author or
    admin → 204; else 403). The author is the account, not the name: it survives a rename, and
    comments whose account is unknown or deleted can only be deleted, by an admin.
  - `POST /api/v1/logs/groups/{id}/merge` `{ "target_id": 12 }`: new entries go to the target (400
    `INVALID_MERGE` for itself or a merged target, 409 `GROUP_ALREADY_MERGED`).
    `POST /api/v1/logs/groups/{id}/unmerge` (ADMIN; 409 `GROUP_NOT_MERGED`).
  - Timeline types add `ASSIGNED`, `UNASSIGNED`, `COMMENTED`, `MERGED`, `MERGED_FROM`, `UNMERGED`
    (fields `assignee`, `related_group_id`).
- A `RESOLVED` group that receives an entry newer than its resolution is reopened as a
  **regression** and raises `REGRESSION` alarm rules; entries of `IGNORED` groups raise no alarms.

### C. Get Log Entry Detail
- **Method:** `GET`
- **Path:** `/api/v1/logs/{id}`
- **Response (`200 OK`):** Returns `LogDetailDto` containing detailed properties, host/service name, stack trace, and correlation list.

### C2. Get Log Context (P10 / 2.3)
- **Method:** `GET`
- **Path:** `/api/v1/logs/{id}/context`
- **Query Parameters:** `before` (int, 0–200, default 50), `after` (int, 0–200, default 50)
- **Response (`200 OK`):** `LogContextDto` — `{ anchor_id, entries, has_more_before, has_more_after,
  window_minutes }`. `entries` are the entries of the **same source and pod** (pod null matches
  null) within ±60 minutes, oldest first, ordered by `(timestamp, id)`, the entry itself included.
  To load more, ask for the context of the first entry with `after=0` (or the last with
  `before=0`); paging from an edge neither skips nor repeats. 404 `LOG_NOT_FOUND`.
- Served by `idx_log_entries_context (source_id, pod_name, timestamp, id)` (V26, built per partition
  concurrently).

### D. Get Real-time Analytics Statistics
- **Method:** `GET`
- **Path:** `/api/v1/logs/stats`
- **Query Parameters:**
  - `windowMinutes` (int, default: 60)
- **Response (`200 OK`):**
  ```json
  {
    "success": true,
    "data": {
      "window_minutes": 60,
      "total_count": 1540,
      "severity_counts": {
        "INFO": 1400,
        "WARN": 100,
        "ERROR": 35,
        "CRITICAL": 5
      }
    },
    "message": "OK",
    "timestamp": "2026-05-25T15:45:00.000Z"
  }
  ```
  *(Note: This endpoint is high-performance cached in Redis with a 1-minute expiration).*

---

## 3b. Log Ingest (`/api/v1/ingest/logs`, `/v1/logs`)

Applications push logs themselves (P10 / 1.2). Only API keys with the `logs:ingest` scope may call
these endpoints (user tokens get `403 ACCESS_DENIED`, with or without a project header); the key is bound to an **HTTP** source (`source_id` at key
creation), and every record is stored under that source. Records go to the `log-raw` topic like
collected logs.

| Method | Path | Body | Success |
|---|---|---|---|
| `POST` | `/api/v1/ingest/logs` | JSON array of records, `{"logs": [...]}` or one record | `202 { data: { accepted } }` |
| `POST` | `/v1/logs` | OTLP `ExportLogsServiceRequest`, `application/x-protobuf` or `application/json` | `200` empty `ExportLogsServiceResponse` (same encoding) |

**JSON record** (snake_case; camelCase accepted): `message` (required), `timestamp` (ISO-8601 or epoch
ms), `severity`, `stack_trace`, `service_name`, `namespace`, `pod_name`, `container_name`, `cluster`,
`attributes` (string map, max 32). `service_name`, `namespace`, `pod_name`, `container_name`, and
`cluster` are truncated to 255 characters without splitting surrogate pairs, and `\u0000` (NUL)
characters are stripped from all texts and attributes (and from collected lines in the processor)
before storage. Attribute keys are truncated to 255 characters too; when two keys become the same,
the last one wins. A missing `timestamp`, one before 1970 or one more than a day ahead of the server
clock is replaced by the current time (collected lines likewise).

**OTLP mapping:** body → message; `exception.stacktrace` → stack trace; `service.name`,
`k8s.namespace.name`, `k8s.pod.name`, `k8s.container.name` / `container.name`, `k8s.cluster.name`
(resource or record attributes) → fields; `severity_number` ranges → severity, else `severity_text`.

**All or nothing:** a request is validated as a whole and answered after Kafka acknowledged every record.

| Error | When |
|---|---|
| `400 INVALID_JSON` / `INVALID_OTLP` / `INVALID_LOG_RECORD` | malformed body (with `Content-Encoding: gzip`, corrupt or non-gzip data and a cut-off first member give 400; bytes after the last complete member may be ignored), a record without message, bad timestamp |
| `403 API_KEY_NO_SOURCE` | key not bound to an existing HTTP source |
| `409 SOURCE_DISABLED` | the source is disabled |
| `413 TOO_MANY_RECORDS` / `PAYLOAD_TOO_LARGE` | > `faultlens.ingest.max-records` (5000) / > `faultlens.ingest.max-body-bytes` (5 MB, applies to both the sent and the unpacked body) |
| `413 PAYLOAD_TOO_LARGE` | the records expand to more than `faultlens.ingest.max-expanded-bytes` (32 MiB): OTLP resource attributes and stack traces are copied into every record. Counted are the copied attribute entries, built exception messages and each event's text and labels. Nothing is counted or sent; send smaller batches |
| `413 RECORD_TOO_LARGE` | a record whose event, as JSON, is over 1,000,000 bytes and would not fit into a Kafka request (control characters take 6 bytes each); the message names the record index, nothing is counted or sent |
| `415 UNSUPPORTED_ENCODING` | `Content-Encoding` is not `gzip`, `x-gzip` or `identity` (case-insensitive), or lists more than one encoding |
| `503 INGEST_UNAVAILABLE` + `Retry-After` | Kafka did not acknowledge within `faultlens.ingest.kafka-timeout-ms` (5 s); retry. Daily lines are given back for records whose send failed or never started (a send that failed with a timeout may still have been written); those still pending may yet be delivered and stay counted |
| `429 INGEST_BUSY` + `Retry-After: 1` | too many requests are being processed at once: more than `faultlens.ingest.max-concurrent-requests` (4) on the instance or `faultlens.ingest.max-concurrent-requests-per-workspace` (2) of the workspace, after waiting up to 2 s (at once when 16 requests of the instance or 4 of the workspace already wait). Nothing is counted or sent; retry |
| `429 QUOTA_EXCEEDED` + `Retry-After` | The workspace's daily log line limit (set per workspace type in the platform settings) would be passed by this request. Every started 4 KB (4,096 UTF-8 bytes) of each event (the longer of `raw_line` and `message`, plus all label keys and values, minimum 1) counts as one line because the quota protects the shared disk; `accepted`, per-request record limits and ingest metrics still count records. The whole request is refused and nothing is counted, so a smaller one may still fit; `Retry-After` is the time until the next UTC midnight, when the count starts again. A workspace owned by a super owner has no limit but is counted. If Redis is down the logs are accepted |

**OpenTelemetry Collector:** a request may hold at most 5,000 records, so set the batch processor to
`send_batch_size: 5000` and `send_batch_max_size: 5000` (the maximum must not be below the size,
whose default is 8192). Both endpoints accept `Content-Encoding: gzip` (and `x-gzip`,
case-insensitive; absent or `identity` for plain), so the `otlphttp` exporter's default gzip
compression works out of the box; the 5 MB limit (`faultlens.ingest.max-body-bytes`) applies to both
the sent and the unpacked body.

Metric: `faultlens_ingest_records_total{source, format=json|otlp, result=accepted|rejected}`.

---

## 4. Anomaly Analysis & Deployments (`/api/v1/analyses`, `/api/v1/deployments`)

Requires authentication.

### A. Get Anomaly Analyses for Log Entry
- **Method:** `GET`
- **Path:** `/api/v1/analyses`
- **Query Parameters:**
  - `logEntryId` (Long, required)
- **Response (`200 OK`):** Returns standard list of analysis reports.

### A2. Trigger Manual Analysis
- **Method:** `POST`
- **Path:** `/api/v1/analyses/trigger/{groupId}`
- **Auth:** EDITOR or ADMIN in the project.
- **Rate limit (P11 / 23):** 30 manual triggers per project and hour (`faultlens.analyzer.manual-trigger-rate-limit-per-hour-per-project`); excess requests answer `429 RATE_LIMITED` with `Retry-After` (fails open if Redis is unavailable).
- **Response (`200 OK`):** Returns the saved `AnalysisResultDto` (or `404 RESOURCE_NOT_FOUND` if the group does not exist or was deleted while the analysis engine ran).

### B. Create Deployment Event
- **Method:** `POST`
- **Path:** `/api/v1/deployments`
- **Auth:** EDITOR/ADMIN token, or an API key with the `deployments:write` scope (see 1b)
- **Request Body (`application/json`):**
  ```json
  {
    "serviceName": "auth-service",
    "version": "v1.1.0",
    "deployedAt": "2026-05-25T15:20:00Z",
    "notes": "Enabled performance optimizations and standard security updates."
  }
  ```
- **Response (`200 OK`):** Returns the saved `DeploymentDto`.

### C. List Deployments
- **Method:** `GET`
- **Path:** `/api/v1/deployments?q=&environment=&page=0&size=50`
- **Query Parameters:** `q` part of the service name (case-insensitive; `%` and `_` are literal),
  `environment` exact match, `page` (from 0), `size` (1-200, default 50). Filtering and paging run in
  the database, newest first.
- **Response (`200 OK`):** a page (`content`, `page`, `size`, `total_elements`, `total_pages`) of
  `DeploymentDto` (`id, service_name, version, environment, deployed_at, deployed_by, status, notes`).

---

## 4b. Alarms (`/api/v1/alarms`)

All endpoints require a bearer token and use the standard `ApiResponse` wrapper; fields are snake_case.

| Method | Path | Description |
|---|---|---|
| `GET` | `/api/v1/alarms?status=&severity=&page=0&size=20` | Paged list, newest first. `status`: `ACTIVE` / `ACKNOWLEDGED` / `RESOLVED`; `size` 1-200 |
| `GET` | `/api/v1/alarms/stats` | `{ active, acknowledged, resolved, open_critical }` (independent of paging) |
| `PUT` | `/api/v1/alarms/{id}/ack` | `ACTIVE` -> `ACKNOWLEDGED`; `400 ALARM_ALREADY_RESOLVED` for resolved alarms |
| `PUT` | `/api/v1/alarms/{id}/resolve` | -> `RESOLVED` (idempotent, keeps the first `resolved_at`) |
| `DELETE` | `/api/v1/alarms/{id}` | `204`; `404` when the alarm does not exist |

Alarm object: `id, rule_id, rule_name, source_id, severity, status, message, triggered_at, resolved_at`.

### Alarm Rules (`/api/v1/alarms/rules`)

`GET/POST /api/v1/alarms/rules`, `GET/PUT/DELETE /api/v1/alarms/rules/{id}`, and `POST /api/v1/alarms/rules/{id}/enable|disable` manage project alarm rules (`THRESHOLD`, `PATTERN`, `NEW_GROUP`, `REGRESSION`).

- **`PATTERN` rules use RE2 syntax (P11 / 23):** patterns are compiled and evaluated with RE2/J for linear-time matching against the first 65,536 characters of each entry's message and stack trace (with a 2-second per-batch evaluation time budget across `PATTERN` rules).
  - **Unsupported Java/PCRE constructs:** lookaround (`(?=...)`, `(?!...)`, `(?<=...)`, `(?<!...)`), backreferences (`\1`), possessive quantifiers (`++`, `*+`, `?+`), and character-class intersection (`&&` inside `[...]`) are rejected on create/update with `400 INVALID_ALARM_RULE`.
  - **RE2 anchor difference:** without `(?m)`, `$` matches only at the very end of the text (not before a trailing `\n`, unlike `java.util.regex`).
  - **Size and complexity limits:** patterns that would be too large with their counted repeats (`{n}`, `{n,}`, `{n,m}`) written out, or whose compiled RE2 program has more than 1,000 instructions, are refused (`.{0,200}` fits, `.{0,500}` does not) as too complex (`400 INVALID_ALARM_RULE`).
- **`pattern_unsupported`:** every `AlarmRuleResponse` includes `pattern_unsupported` (`boolean`). It is `true` only for previously stored `PATTERN` rules that RE2 cannot compile or that exceed these limits; such rules are skipped during evaluation (logging a server `WARN` once per rule/pattern until changed) until updated to a valid RE2 pattern.

## 5. Real-time Log Stream WebSocket (`/ws/logs`)

A stateless, full-duplex WebSocket stream intended for front-end dashboards to receive parsed, structured logs instantly. A connection shows one project: its log entries, its alarms and the user's assignments in it.

- **Endpoint:** `ws://localhost:3500/ws/logs?project={id}`
- **Authentication (required):** send the JWT from `/api/v1/auth/login` as WebSocket sub-protocols `["bearer", <token>]`. Browsers cannot set an `Authorization` header on WebSocket requests, and a query parameter would leak the token into proxy/access logs.
  ```js
  const ws = new WebSocket("ws://localhost:3500/ws/logs?project=1", ["bearer", token]);
  // server selects the "bearer" sub-protocol: ws.protocol === "bearer"
  ```
  CLI example: `wscat -c 'ws://localhost:3500/ws/logs?project=1' -s bearer -s <token> -o http://localhost:3000`
- **Handshake rejections:**
  | Status | Reason |
  |---|---|
  | `400` | `project` is missing, repeated or not a positive number |
  | `401` | Missing, malformed, wrongly signed or expired token |
  | `403` | `Origin` not in `CORS_ORIGINS` (same allow-list as the REST API), or no access to the project |
  | `429` | Per-user connection limit reached (`faultlens.ws.max-connections-per-user`, default 20) |
  | `503` | Global connection limit reached (`faultlens.ws.max-connections`, default 1000) |
- **Token expiry:** the server checks open sessions every 10 seconds and closes those whose token has expired with close code **`4401` (`Token expired`)**. Clients should not auto-retry on `4401`; reconnect after obtaining a new token.
- **Lost access:** when the user loses access to the project (removed, deleted), the session is closed with **`4403` (`Project access lost`)**, normally at once. Should the announcement between the instances get lost, the check of all open sessions closes it within about 5 seconds (`faultlens.ws.access-recheck-ms`). Clients should not reconnect to that project.
- **Message Payload Broadcast (Server to Client):**
  ```json
  {
    "id": "e458e0a3-f033-4f9e-a0e2-882ab6182c12",
    "source": "ssh",
    "cluster": "127.0.0.1",
    "service_name": "Lokal Sunucu",
    "severity": "INFO",
    "message": "[2026-05-25 15:00:00] [INFO] Request completed in 45ms.",
    "raw_line": "[2026-05-25 15:00:00] [INFO] Request completed in 45ms.",
    "timestamp": "2026-05-25T15:00:00Z",
    "labels": {
      "sourceId": "1"
    }
  }
  ```

---

## 6. Swagger JWT Authorization Guideline

To test protected endpoints using the Swagger UI:
1. Log in via `POST /api/v1/auth/login` to obtain the bearer JWT token.
2. Copy the token value from the response `data.token`.
3. In Swagger UI (`http://localhost:3500/swagger-ui/index.html`), click the **Authorize (padlock)** button in the top-right corner.
4. Paste the copied token value and click **Authorize**.
5. You can now execute and test all protected endpoints seamlessly.
