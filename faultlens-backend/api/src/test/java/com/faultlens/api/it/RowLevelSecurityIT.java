package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.faultlens.api.config.TenantAwareDataSource;
import com.faultlens.api.security.JwtService;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.common.tenant.TenantScope;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.Date;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.FieldSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The second lock (P11 / 8): what the database itself shows and accepts, for SQL that names no
 * project. {@code app} is the application's own JdbcTemplate, {@code owner} a connection of the tests.
 */
class RowLevelSecurityIT extends AbstractIntegrationTest {
    /** The tables with a policy, and how to add a row: without its ids, so that they can be left out. */
    private static final Map<String, String> INSERTS = inserts();
    static final List<String> PROTECTED = List.copyOf(INSERTS.keySet());
    private static final String VIEW = "log_entries_scoped";

    /**
     * Everything the application's role may do, table by table. A new table gets no rights by itself;
     * whoever gives it some decides here whether it needs a policy.
     */
    private static final Map<String, String> RIGHTS = new TreeMap<>(Map.ofEntries(
            Map.entry("log_sources", "DELETE, INSERT, SELECT, UPDATE"),
            Map.entry("log_groups", "INSERT, SELECT, UPDATE"),
            Map.entry("log_group_comments", "DELETE, INSERT, SELECT, UPDATE"),
            // V40: deleting an account rewrites its former name in the entries linked to it, nothing else.
            Map.entry("log_group_events", "INSERT, SELECT, UPDATE(actor), UPDATE(payload)"),
            Map.entry("analyses", "DELETE, INSERT, SELECT"),
            Map.entry("alarms", "DELETE, INSERT, SELECT, UPDATE"),
            Map.entry("alarm_rules", "DELETE, INSERT, SELECT, UPDATE"),
            Map.entry("api_keys", "INSERT, SELECT, UPDATE"),
            Map.entry("deployments", "INSERT, SELECT"),
            Map.entry(VIEW, "DELETE, INSERT, SELECT"),
            // Platform tables, without a policy: needed to find out which project somebody may use.
            Map.entry("users", "DELETE, INSERT, SELECT, UPDATE"),
            Map.entry("user_identities", "DELETE, INSERT, SELECT, UPDATE"),
            Map.entry("auth_tokens", "DELETE, INSERT, SELECT, UPDATE"),
            Map.entry("pending_registrations", "DELETE, INSERT, SELECT, UPDATE"),
            Map.entry("notification_settings", "DELETE, INSERT, SELECT, UPDATE"),
            Map.entry("system_settings", "SELECT, UPDATE"),
            // Columns, not tables (V34 + V39 + V45 + V49): who may create, rename, soft-delete, restore and convert them, and nothing else.
            Map.entry("workspaces", "INSERT(name), INSERT(slug), INSERT(type), SELECT, UPDATE(deleted_at), UPDATE(name), UPDATE(purge_after), UPDATE(slug), UPDATE(type)"),
            Map.entry("workspace_members", "DELETE, INSERT, SELECT, UPDATE"),
            // V44: looked up by token before a workspace is known. Whom it invites, and as what, never changes.
            Map.entry("workspace_invitations", "DELETE, INSERT, SELECT, UPDATE(accepted_at), UPDATE(accepted_by), "
                    + "UPDATE(expires_at), UPDATE(invited_by), UPDATE(revoked_at), UPDATE(token_hash)"),
            Map.entry("projects", "INSERT(name), INSERT(slug), INSERT(workspace_id), SELECT, UPDATE(deleted_at), "
                    + "UPDATE(name), UPDATE(slug)"),
            Map.entry("project_members", "DELETE, INSERT, SELECT, UPDATE"),
            // V46: the right that lifts every quota is given by hand, as the schema owner; the application only reads it.
            Map.entry("platform_owners", "SELECT"),
            // V47: the notices about the daily lines are claimed once per day and threshold, and old ones are deleted.
            Map.entry("workspace_quota_notices", "DELETE, INSERT, SELECT")));

    /** Has a project_id, but no data of the project: it says who may use one, and is read to decide that. */
    private static final List<String> REVIEWED_WITHOUT_POLICY = List.of("project_members");

    /** Tables with INSERT rights whose primary key is a foreign key rather than a BIGSERIAL sequence. */
    private static final List<String> WITHOUT_ID_SEQUENCE = List.of(
            "workspace_members", "project_members", "pending_registrations",
            "workspace_quota_notices");

    @Autowired
    private JdbcTemplate app;
    @Autowired
    private JwtService jwt;

    private final JdbcTemplate owner = ownerJdbc();
    private TenantFixture tenants;
    private TenantScope own;
    private TenantScope foreign;

    private static Map<String, String> inserts() {
        Map<String, String> inserts = new LinkedHashMap<>();
        inserts.put("log_sources", "(name, type%s) values ('rls', 'HTTP'%s)");
        inserts.put("log_groups", "(fingerprint, first_message, severity%s) values (gen_random_uuid()::text, 'rls', 'INFO'%s)");
        inserts.put("log_group_comments", "(author, body, group_id%s) values ('rls', 'rls', :group%s)");
        inserts.put("log_group_events", "(type, group_id%s) values ('CREATED', :group%s)");
        inserts.put("analyses", "(root_cause%s) values ('rls'%s)");
        inserts.put("alarms", "(rule_name, severity, status, triggered_at%s) values ('rls', 'INFO', 'ACTIVE', now()%s)");
        inserts.put("alarm_rules", "(name, type, severity%s) values ('rls', 'NEW_GROUP', 'INFO'%s)");
        inserts.put("api_keys", "(name, prefix, secret_hash, scopes%s) values ('rls', left(gen_random_uuid()::text, 16), '', ''%s)");
        inserts.put("deployments", "(service_name, deployed_at%s) values ('rls', now()%s)");
        return inserts;
    }

    /** One row per table and project, two in the foreign one. */
    @BeforeEach
    void setUp() {
        tenants = new TenantFixture(owner, jwt);
        own = tenants.project(tenants.workspace());
        foreign = tenants.project(tenants.workspace());
        for (TenantScope project : List.of(own, foreign, foreign)) {
            PROTECTED.forEach(table -> owner.execute(insert(table, project)));
            owner.execute(insertEntry("log_entries", project));
        }
    }

    /** The rows are bare; other tests look at the rows of all projects and expect complete ones. */
    @AfterEach
    void cleanUp() {
        for (String table : concat(PROTECTED.reversed(), "log_entries")) {
            owner.update("delete from " + table + " where project_id in (?, ?)", own.projectId(), foreign.projectId());
        }
        tenants.cleanUp();
    }

    /** If this fails, every other test of this class (and all ITs) would pass without a lock. */
    @Test
    void theApplicationIsTheRestrictedRole() {
        assertThat(app.queryForMap("""
                select session_user::text as session, current_user::text as role, rolsuper, rolbypassrls, rolcreatedb,
                       rolcreaterole, rolreplication, has_schema_privilege('public', 'CREATE') as creates,
                       (select count(*) from pg_class where relowner = r.oid) as owned,
                       (select count(*) from pg_auth_members where member = r.oid) as memberships
                  from pg_roles r where rolname = current_user"""))
                .isEqualTo(Map.of("session", APP_ROLE, "role", APP_ROLE, "rolsuper", false, "rolbypassrls", false,
                        "rolcreatedb", false, "rolcreaterole", false, "rolreplication", false, "creates", false,
                        "owned", 0L, "memberships", 0L));
    }

    /* ── Reading ────────────────────────────────────────────── */

    @ParameterizedTest
    @FieldSource("PROTECTED")
    void anUnfilteredQueryCountsOnlyTheOwnProject(String table) {
        String count = "select count(*) from " + table;

        assertThat(in(own, () -> app.queryForObject(count, Long.class))).isEqualTo(ownerCount(table, own)).isPositive();
        assertThat(app.queryForObject(count, Long.class)).as("without a scope").isZero();
        assertThat(TenantContext.runAsSystem("test", () -> app.queryForObject(count, Long.class)))
                .as("system scope").isGreaterThanOrEqualTo(ownerCount(table, own) + ownerCount(table, foreign));
        assertThat(in(new TenantScope(foreign.workspaceId(), own.projectId(), false), () -> app.queryForObject(count, Long.class)))
                .as("project of another workspace").isZero();
    }

    @Test
    void logEntriesAreOnlyVisibleThroughTheView() {
        String count = "select count(*) from " + VIEW;

        assertThat(in(own, () -> app.queryForObject(count, Long.class))).isEqualTo(1);
        assertThat(in(foreign, () -> app.queryForObject(count, Long.class))).isEqualTo(2);
        assertThat(app.queryForObject(count, Long.class)).as("without a scope").isZero();
        assertThat(TenantContext.runAsSystem("test", () -> app.queryForObject(count, Long.class)))
                .as("there is no system scope for log entries").isZero();
        assertThat(in(new TenantScope(foreign.workspaceId(), own.projectId(), false), () -> app.queryForObject(count, Long.class)))
                .as("project of another workspace").isZero();
    }

    @Test
    void theTableOfLogEntriesAndItsPartitionsAreClosed() {
        LocalDate future = LocalDate.of(2099, 3, 4); // a partition created after the rights were given
        owner.queryForObject("select faultlens_ensure_log_partitions(?, ?)", Integer.class, Date.valueOf(future), Date.valueOf(future));
        try {
            List<String> tables = owner.queryForList("select inhrelid::regclass::text from pg_inherits "
                    + "where inhparent = 'log_entries'::regclass", String.class);
            assertThat(tables).contains("log_entries_20990304", "log_entries_default").hasSizeGreaterThan(8);
            for (String table : concat(tables, "log_entries")) {
                for (String sql : List.of("select count(*) from " + table, "delete from " + table,
                        "update " + table + " set message = ''", insertEntry(table, own))) {
                    isDenied(() -> in(own, () -> app.execute(sql)));
                    isDenied(() -> TenantContext.runAsSystem("test", () -> app.execute(sql)));
                }
            }
        } finally {
            owner.execute("drop table log_entries_20990304");
        }
    }

    /* ── Writing ────────────────────────────────────────────── */

    @ParameterizedTest
    @FieldSource("PROTECTED")
    void aRowOfAnotherProjectCannotBeAdded(String table) {
        long before = ownerCount(table, foreign);

        refusedByPolicy(() -> in(own, () -> app.execute(insert(table, foreign))), table);
        refusedByPolicy(() -> in(own, () -> app.execute(insert(table, new TenantScope(foreign.workspaceId(), own.projectId(), false)))), table);
        refusedByPolicy(() -> app.execute(insert(table, own)), table); // without a scope
        in(own, () -> app.execute(insert(table, own)));

        assertThat(ownerCount(table, own)).isEqualTo(2);
        assertThat(ownerCount(table, foreign)).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"log_sources", "log_groups", "log_group_comments", "alarms", "alarm_rules", "api_keys"})
    void aRowCannotBeMovedToAnotherProject(String table) {
        String move = "update " + table + " set workspace_id = " + foreign.workspaceId() + ", project_id = " + foreign.projectId();

        refusedByPolicy(() -> in(own, () -> app.execute(move)), table);
        assertThat(ownerCount(table, own)).isEqualTo(1);
    }

    @Test
    void unfilteredChangesOnlyReachTheOwnProject() {
        for (String table : List.of("log_sources", "log_group_comments", "analyses", "alarms", "alarm_rules", VIEW)) {
            assertThat(in(own, () -> app.update("delete from " + table))).as(table).isEqualTo(1);
        }
        assertThat(in(own, () -> app.update("update log_groups set severity = 'ERROR'"))).isEqualTo(1);
        for (String table : List.of("log_sources", "log_group_comments", "analyses", "alarms", "alarm_rules", "log_entries")) {
            assertThat(ownerCount(table, foreign)).as(table).isEqualTo(2);
        }
        assertThat(owner.queryForObject("select count(*) from log_groups where severity = 'ERROR' and project_id = ?",
                Long.class, foreign.projectId())).isZero();
    }

    /** V40 granted UPDATE (actor, payload) on log_group_events; V42 restricts it to system scope only. */
    @Test
    void logGroupEventsCanOnlyBeUpdatedInSystemScope() {
        owner.update("update log_group_events set actor = 'original', payload = '{\"assignee\":\"original\"}'::jsonb "
                + "where project_id = ?", own.projectId());
        assertThat(owner.queryForMap("""
                select polname, polpermissive, polcmd::text as cmd
                  from pg_policy
                 where polrelid = 'log_group_events'::regclass and polname = 'events_update_system_only'
                """)).isEqualTo(Map.of("polname", "events_update_system_only", "polpermissive", false, "cmd", "w"));

        // Tenant-scoped and unscoped UPDATEs match 0 rows and leave the timeline entry untouched.
        assertThat(in(own, () -> app.queryForObject("select count(*) from log_group_events", Long.class))).isEqualTo(1L);
        assertThat(in(own, () -> app.update("update log_group_events set actor = 'tampered'"))).isZero();
        assertThat(in(own, () -> app.update("update log_group_events set payload = '{}'::jsonb"))).isZero();
        assertThat(app.update("update log_group_events set actor = 'tampered'")).isZero();
        assertThat(owner.queryForObject("select actor from log_group_events where project_id = ?",
                String.class, own.projectId())).isEqualTo("original");
        assertThat(owner.queryForObject("select payload->>'assignee' from log_group_events where project_id = ?",
                String.class, own.projectId())).isEqualTo("original");

        // System scope can rewrite actor/payload (AccountNameScrubber), while other columns stay closed.
        isDenied(() -> TenantContext.runAsSystem("test",
                () -> app.update("update log_group_events set type = 'TAMPERED' where project_id = ?", own.projectId())));
        assertThat(TenantContext.runAsSystem("test", () -> app.update(
                "update log_group_events set actor = 'deleted-1', payload = '{\"assignee\":\"deleted-1\"}'::jsonb "
                        + "where project_id = ?",
                own.projectId()))).isEqualTo(1);
        assertThat(owner.queryForObject("select actor from log_group_events where project_id = ?",
                String.class, own.projectId())).isEqualTo("deleted-1");
        assertThat(owner.queryForObject("select payload->>'assignee' from log_group_events where project_id = ?",
                String.class, own.projectId())).isEqualTo("deleted-1");
    }

    @Test
    void theViewAcceptsOnlyEntriesOfTheOwnProject() {
        in(own, () -> app.execute(insertEntry(VIEW, own)));

        assertThatThrownBy(() -> in(own, () -> app.execute(insertEntry(VIEW, foreign))))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasStackTraceContaining("new log entry is in another workspace"); // the trigger is asked first
        for (TenantScope scope : new TenantScope[] {null, new TenantScope(null, null, true)}) {
            assertThatThrownBy(() -> TenantContext.runWithScope(scope, () -> app.execute(insertEntry(VIEW, foreign))))
                    .isInstanceOf(DataIntegrityViolationException.class)
                    .hasStackTraceContaining("violates check option for view \"log_entries_scoped\"");
        }
        TenantScope neighbour = tenants.project(own.workspaceId());
        assertThatThrownBy(() -> in(own, () -> app.execute(insertEntry(VIEW, neighbour))))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasStackTraceContaining("violates check option for view \"log_entries_scoped\"");
        isDenied(() -> in(own, () -> app.execute("update " + VIEW + " set message = ''")));
        // The application never changes entries; the view would refuse a move even if it could.
        assertThatThrownBy(() -> owner.execute((Connection connection) -> {
            try (var statement = connection.createStatement()) {
                connection.setAutoCommit(false);
                statement.execute("select set_config('app.workspace_id', '" + own.workspaceId() + "', true), "
                        + "set_config('app.project_id', '" + own.projectId() + "', true)");
                return statement.executeUpdate("update " + VIEW + " set project_id = " + foreign.projectId());
            } finally {
                connection.rollback();
                connection.setAutoCommit(true);
            }
        })).hasStackTraceContaining("violates check option for view \"log_entries_scoped\"");
        assertThat(ownerCount("log_entries", own)).isEqualTo(2);
        assertThat(ownerCount("log_entries", foreign)).isEqualTo(2);
    }

    /** The right project with a wrong workspace, also in a partition that is created later. */
    @Test
    void theViewAcceptsOnlyEntriesOfTheOwnWorkspace() {
        TenantScope mixed = new TenantScope(foreign.workspaceId(), own.projectId(), false);
        LocalDate future = LocalDate.of(2099, 3, 5);
        owner.queryForObject("select faultlens_ensure_log_partitions(?, ?)", Integer.class, Date.valueOf(future), Date.valueOf(future));
        try {
            for (String time : List.of("now()", "'2099-03-05 12:00+00'", "'2001-01-01'")) {
                assertThatThrownBy(() -> in(own, () -> app.execute(insertEntry(VIEW, mixed).replace("now()", time)))).as(time)
                        .isInstanceOf(DataIntegrityViolationException.class)
                        .hasStackTraceContaining("new log entry is in another workspace");
            }
            // With the settings mixed as well, the view is closed: that project is not in that workspace.
            assertThatThrownBy(() -> in(mixed, () -> app.execute(insertEntry(VIEW, mixed))))
                    .hasStackTraceContaining("violates check option for view \"log_entries_scoped\"");
        } finally {
            owner.execute("drop table log_entries_20990305");
        }
        assertThat(ownerCount("log_entries", own)).isEqualTo(1);
    }

    /** The lock belongs to the settings: another login with the rights of the role is held as well. */
    @Test
    void aMemberOfTheRoleCannotChooseTheWorkspaceEither() throws SQLException {
        TenantScope mixed = new TenantScope(foreign.workspaceId(), own.projectId(), false);
        owner.execute("create role rls_it_member login password 'x' in role " + APP_ROLE);
        try (Connection connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), "rls_it_member", "x");
             var statement = connection.createStatement()) {
            statement.execute("select set_config('app.workspace_id', '" + own.workspaceId() + "', false), "
                    + "set_config('app.project_id', '" + own.projectId() + "', false)");
            assertThat(statement.executeUpdate(insertEntry(VIEW, own))).isEqualTo(1);
            assertThatThrownBy(() -> statement.execute(insertEntry(VIEW, mixed)))
                    .hasMessageContaining("new log entry is in another workspace");
            statement.execute("select set_config('app.workspace_id', '', false)");
            assertThatThrownBy(() -> statement.execute(insertEntry(VIEW, own)))
                    .hasMessageContaining("new log entry is in another workspace");
        } finally {
            owner.execute("drop role rls_it_member");
        }
        assertThat(ownerCount("log_entries", own)).isEqualTo(2);
    }

    /** Maintenance and a restore work on the rows of all workspaces, without settings. */
    @Test
    void theOwnerWithoutSettingsIsNotHeldByTheTrigger() {
        owner.execute(insertEntry("log_entries", new TenantScope(foreign.workspaceId(), own.projectId(), false)));

        assertThat(owner.update("update log_entries set workspace_id = ? where project_id = ? and workspace_id = ?",
                own.workspaceId(), own.projectId(), foreign.workspaceId())).isEqualTo(1);
    }

    /** Until V32 such a row silently landed in project 1. */
    @Test
    void anInsertWithoutIdsFails() {
        for (String table : PROTECTED) {
            String sql = "insert into " + table + " " + INSERTS.get(table).formatted("", "").replace(":group", group(own));
            assertThatThrownBy(() -> owner.execute(sql)).as(table).hasStackTraceContaining("violates not-null constraint");
            assertThatThrownBy(() -> TenantContext.runAsSystem("test", () -> app.execute(sql))).as(table)
                    .hasStackTraceContaining("violates not-null constraint");
        }
        for (String table : List.of("log_entries", VIEW, "log_entries_default")) {
            assertThatThrownBy(() -> owner.execute("insert into " + table + " (severity, message, timestamp) "
                    + "values ('INFO', 'no project', '2001-01-01')")).as(table).isInstanceOf(DataAccessException.class);
        }
        assertThat(owner.queryForObject("select count(*) from pg_attribute a join pg_class c on c.oid = a.attrelid "
                + "where a.attname in ('workspace_id', 'project_id') and a.atthasdef and c.relkind in ('r', 'p')", Long.class))
                .as("columns with a default, partitions included").isZero();
    }

    /* ── The lock itself ────────────────────────────────────── */

    /** One physical connection, borrowed again and again, like the pool of the application does. */
    @Test
    void aPooledConnectionKeepsNothingOfThePreviousCheckout() {
        try (HikariDataSource pool = new HikariDataSource()) {
            pool.setJdbcUrl(POSTGRES.getJdbcUrl());
            pool.setUsername(APP_ROLE);
            pool.setPassword(APP_ROLE_PASSWORD);
            pool.setMaximumPoolSize(1);
            JdbcTemplate single = new JdbcTemplate(new TenantAwareDataSource(pool));
            String seen = "select pg_backend_pid() as pid, (select count(*) from alarms) as alarms, (select count(*) from "
                    + VIEW + ") as entries";

            List<Object> first = in(foreign, () -> List.copyOf(single.queryForMap(seen).values()));
            List<Object> unscoped = List.copyOf(single.queryForList(seen).getFirst().values());
            List<Object> second = in(own, () -> List.copyOf(single.queryForMap(seen).values()));
            TenantContext.runAsSystem("test", () -> single.queryForMap(seen));
            List<Object> afterSystem = in(own, () -> List.copyOf(single.queryForMap(seen).values()));

            Object pid = first.getFirst();
            assertThat(first).containsExactly(pid, 2L, 2L);
            assertThat(unscoped).containsExactly(pid, 0L, 0L);
            assertThat(second).containsExactly(pid, 1L, 1L);
            assertThat(afterSystem).containsExactly(pid, 1L, 1L);
        }
    }

    @Test
    void theApplicationCannotOpenTheLock() {
        String ownerName = POSTGRES.getUsername();
        for (String sql : List.of(
                "alter table alarms disable row level security",
                "alter table alarms no force row level security",
                "drop policy project_scope on alarms",
                "create policy open on alarms using (true)",
                "alter table alarms add column x int",
                "alter table alarms owner to " + APP_ROLE,
                "drop table alarms",
                "truncate alarms",
                "grant select on log_entries to " + APP_ROLE,
                "create or replace view " + VIEW + " as select * from log_entries",
                "create table mine (id int)",
                "create function mine() returns int language sql as 'select 1'",
                "create role another",
                "alter role " + APP_ROLE + " bypassrls",
                "set role " + ownerName,
                "set session authorization " + ownerName,
                "select faultlens_ensure_log_partitions(current_date, current_date)",
                "select count(*) from flyway_schema_history",
                "update flyway_schema_history set success = false",
                "update workspaces set allow_host_sources = true",
                "insert into workspaces (slug, name, type, allow_host_sources) values ('mine', 'mine', 'COMPANY', true)",
                "update projects set workspace_id = 2",
                "insert into projects (workspace_id, slug, name, created_at) values (1, 'mine', 'mine', now())",
                "delete from projects",
                "delete from workspaces")) {
            assertThatThrownBy(() -> TenantContext.runAsSystem("test", () -> app.execute(sql))).as(sql)
                    .hasStackTraceContaining("ERROR: ")
                    .satisfies(ex -> assertThat(ex).rootCause().hasMessageMatching(
                            "(?s)ERROR: (must be owner of|permission denied).*"));
        }
        // Instead of hiding rows, PostgreSQL refuses to answer without its policies.
        assertThatThrownBy(() -> app.execute("set row_security = off; select count(*) from alarms"))
                .hasStackTraceContaining("query would be affected by row-level security policy");
        app.execute("reset row_security");
    }

    /* ── Nothing is forgotten ───────────────────────────────── */

    /** Reads the catalog, so a table that a later migration adds is checked without being named here. */
    @Test
    void everyTableWithAProjectIdIsProtected() {
        assertThat(unprotectedTables()).isEmpty();

        // The check itself: it must see what it is here for.
        owner.execute("create table rls_forgotten (id int, project_id bigint)");
        owner.execute("create table rls_policy_forgotten (id int, project_id bigint)");
        owner.execute("create view rls_open_view as select * from alarms");
        owner.execute("create view rls_checked_view with (security_invoker = true) as select * from alarms");
        owner.execute("create materialized view rls_copy as select * from alarms");
        owner.execute("create function rls_definer() returns bigint language sql security definer as 'select count(*) from alarms'");
        try {
            assertThat(unprotectedTables()).as("no rights, no danger").isEmpty();
            owner.execute("grant select on rls_forgotten to public");
            owner.execute("grant insert on rls_policy_forgotten to " + APP_ROLE);
            owner.execute("grant select (id) on rls_open_view to " + APP_ROLE);
            owner.execute("grant select on rls_checked_view, rls_copy to " + APP_ROLE);
            owner.execute("alter table rls_policy_forgotten enable row level security");

            assertThat(unprotectedTables()).containsExactlyInAnyOrder("rls_forgotten", "rls_open_view", "rls_copy");
            assertThat(tablesWithoutAPolicy()).containsExactly("rls_policy_forgotten");
            assertThat(definerFunctions()).containsExactly("rls_definer()");
        } finally {
            owner.execute("drop function rls_definer()");
            owner.execute("drop materialized view rls_copy");
            owner.execute("drop view rls_open_view, rls_checked_view");
            owner.execute("drop table rls_forgotten, rls_policy_forgotten");
        }
        assertThat(tablesWithoutAPolicy()).isEmpty();
        assertThat(definerFunctions()).as("functions that run with the rights of the owner").isEmpty();
    }

    /**
     * Relations the role can touch that show it the rows of all projects: tables with a project_id
     * but without row level security, and views that read with the rights of their owner.
     */
    private List<String> unprotectedTables() {
        return owner.queryForList("""
                select c.relname from pg_class c
                 where c.relnamespace = 'public'::regnamespace
                   and has_any_column_privilege(?, c.oid, 'SELECT, INSERT, UPDATE, REFERENCES')
                   and ((c.relkind in ('r', 'p', 'f') and not c.relrowsecurity
                         and exists (select from pg_attribute a where a.attrelid = c.oid and a.attname = 'project_id'))
                     or c.relkind = 'm'
                     or (c.relkind = 'v' and not coalesce('security_invoker=true' = any (c.reloptions), false)))
                """, String.class, APP_ROLE).stream()
                .filter(name -> !REVIEWED_WITHOUT_POLICY.contains(name) && !VIEW.equals(name)).toList();
    }

    private List<String> tablesWithoutAPolicy() {
        return owner.queryForList("select relname from pg_class c where relnamespace = 'public'::regnamespace and relrowsecurity "
                + "and not exists (select from pg_policy where polrelid = c.oid)", String.class);
    }

    private List<String> definerFunctions() {
        return owner.queryForList("select oid::regprocedure::text from pg_proc where prosecdef "
                + "and pronamespace = 'public'::regnamespace and has_function_privilege(?, oid, 'EXECUTE')", String.class, APP_ROLE);
    }

    /** The one view that reads with the owner's rights is filtered and checks what is written. */
    @Test
    void theViewOfLogEntriesFiltersByTheProject() {
        Map<String, Object> view = owner.queryForMap("select view_definition, check_option from information_schema.views "
                + "where table_name = ?", VIEW);
        assertThat(view.get("check_option")).isEqualTo("LOCAL");
        assertThat(view.get("view_definition").toString())
                .contains("(project_id = (NULLIF(current_setting('app.project_id'::text, true), ''::text))::bigint)")
                .contains("(projects.workspace_id = (NULLIF(current_setting('app.workspace_id'::text, true), ''::text))::bigint)");
        assertThat(columns(VIEW)).as("a new column of the table belongs into the view").isEqualTo(columns("log_entries"));
    }

    @Test
    void theRoleHasExactlyTheseRights() {
        Map<String, String> tables = owner.query("""
                select c.relname, string_agg(p.privilege_type, ', ' order by p.privilege_type) as rights
                  from pg_class c, aclexplode(c.relacl) p
                 where c.relnamespace = 'public'::regnamespace and c.relkind <> 'S' and p.grantee in (0, ?::regrole)
                 group by c.relname
                """, (rs, row) -> Map.entry(rs.getString(1), rs.getString(2)), APP_ROLE).stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue, (a, b) -> a, TreeMap::new));
        owner.query("""
                select c.relname, p.privilege_type || '(' || a.attname || ')'
                  from pg_attribute a join pg_class c on c.oid = a.attrelid, aclexplode(a.attacl) p
                 where c.relnamespace = 'public'::regnamespace and p.grantee in (0, ?::regrole)
                """, rs -> {
                    tables.merge(rs.getString(1), rs.getString(2), (a, b) -> a + ", " + b);
                }, APP_ROLE);

        // The order in which PostgreSQL lists column rights is not defined.
        tables.replaceAll((table, rights) -> Stream.of(rights.split(", ")).sorted().collect(Collectors.joining(", ")));
        assertThat(tables).isEqualTo(RIGHTS);
        assertThat(owner.queryForList("select sequencename from pg_sequences where schemaname = 'public' "
                + "and has_sequence_privilege(?, format('%I.%I', schemaname, sequencename), 'USAGE, SELECT, UPDATE')",
                String.class, APP_ROLE)).as("sequences of the tables the role inserts into")
                .containsExactlyInAnyOrderElementsOf(RIGHTS.entrySet().stream()
                        .filter(entry -> entry.getValue().contains("INSERT") && !WITHOUT_ID_SEQUENCE.contains(entry.getKey()))
                        .map(entry -> (entry.getKey().equals(VIEW) ? "log_entries" : entry.getKey()) + "_id_seq").toList());
        assertThat(owner.queryForObject("select count(*) from pg_default_acl", Long.class)).as("default privileges").isZero();
    }

    /* ── Helpers ────────────────────────────────────────────── */

    private List<String> columns(String relation) {
        return owner.queryForList("select column_name from information_schema.columns where table_name = ? "
                + "order by ordinal_position", String.class, relation);
    }

    private long ownerCount(String table, TenantScope project) {
        return owner.queryForObject("select count(*) from " + table + " where project_id = ?", Long.class, project.projectId());
    }

    private String insert(String table, TenantScope project) {
        return "insert into " + table + " " + INSERTS.get(table)
                .formatted(", workspace_id, project_id", ", " + project.workspaceId() + ", " + project.projectId())
                .replace(":group", group(project));
    }

    /** Any group of the project; a comment or event needs one. */
    private String group(TenantScope project) {
        List<Long> groups = owner.queryForList("select id from log_groups where project_id = ? limit 1", Long.class, project.projectId());
        return groups.isEmpty() ? "null" : groups.getFirst().toString();
    }

    private static String insertEntry(String table, TenantScope project) {
        return "insert into " + table + " (severity, message, timestamp, workspace_id, project_id) values ('INFO', 'rls-"
                + UUID.randomUUID() + "', now(), " + project.workspaceId() + ", " + project.projectId() + ")";
    }

    private static List<String> concat(List<String> list, String one) {
        return Stream.concat(list.stream(), Stream.of(one)).toList();
    }

    private static <T> T in(TenantScope project, Supplier<T> work) {
        return TenantContext.runWithScope(project, work);
    }

    private static void in(TenantScope project, Runnable work) {
        TenantContext.runWithScope(project, work);
    }

    private static void isDenied(ThrowingCallable work) {
        assertThatThrownBy(work).hasStackTraceContaining("permission denied for ");
    }

    private static void refusedByPolicy(ThrowingCallable work, String table) {
        assertThatThrownBy(work).hasStackTraceContaining("new row violates row-level security policy for table \"" + table + "\"");
    }
}
