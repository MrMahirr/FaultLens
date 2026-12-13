package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * V31 on an installation with data: a name becomes the id of the account that has it now, unless that
 * account is younger than the row. It is a match by name, not a proof: see "Known limit" in V31.
 */
class ActorIdMigrationIT extends AbstractIntegrationTest {
    /** A stored name and the id that belongs to it. */
    private record ActorColumn(String table, String name, String id) {
    }

    private static final List<ActorColumn> COLUMNS = List.of(
            new ActorColumn("log_groups", "assignee", "assignee_user_id"),
            new ActorColumn("log_groups", "resolved_by", "resolved_by_user_id"),
            new ActorColumn("log_group_comments", "author", "author_user_id"),
            new ActorColumn("log_group_events", "actor", "actor_user_id"),
            new ActorColumn("alarm_rules", "created_by", "created_by_user_id"),
            new ActorColumn("api_keys", "created_by", "created_by_user_id"));

    @Test
    void namesOfExistingAccountsGetTheirIdAndAllOthersStayUnknown() throws Exception {
        withMigratedData(s -> {
            for (ActorColumn column : COLUMNS) {
                assertThat(idOf(s, column, "ayse")).as("%s of an account", column).isEqualTo(number(s,
                        "SELECT id FROM users WHERE username = 'ayse'"));
                assertThat(idOf(s, column, "no-date")).as("%s of an account without a date", column)
                        .isEqualTo(number(s, "SELECT id FROM users WHERE username = 'no-date'"));
                assertThat(idOf(s, column, "gone")).as("%s without an account", column).isNull();
                assertThat(idOf(s, column, "reused")).as("%s older than the account with this name", column).isNull();
                assertThat(idOf(s, column, "Ayse")).as("%s in another spelling", column).isNull();
            }
            assertThat(number(s, "SELECT count(*) FROM log_group_events WHERE actor IS NULL AND actor_user_id IS NULL"))
                    .isEqualTo(1);
        });
    }

    @Test
    void theConstraintsAreValidatedAndTheIndexesUsable() throws Exception {
        withMigratedData(s -> {
            assertThat(number(s, "SELECT count(*) FROM pg_constraint WHERE contype = 'f' AND convalidated "
                    + "AND confrelid = 'users'::regclass AND confdeltype = 'n' AND conname LIKE '%\\_user\\_fk'"))
                    .isEqualTo(COLUMNS.size());
            assertThat(number(s, "SELECT count(*) FROM pg_index WHERE indisvalid AND indexrelid::regclass::text IN ("
                    + "'idx_log_groups_assignee_user', 'idx_log_groups_resolved_by_user', "
                    + "'idx_log_group_comments_author_user', 'idx_log_group_events_actor_user')")).isEqualTo(4);
        });
    }

    @Test
    void deletingAnAccountKeepsTheRowsAndTheirNames() throws Exception {
        withMigratedData(s -> {
            s.execute("DELETE FROM users WHERE username = 'ayse'");
            for (ActorColumn column : COLUMNS) {
                assertThat(idOf(s, column, "ayse")).as("%s", column).isNull(); // fails without the row
            }
        });
    }

    /** It commits statement by statement, so it must be repeatable after a run that broke off. */
    @Test
    void theMigrationCanBeRunAgain() throws Exception {
        String database = migratedDatabase();
        try {
            try (Connection connection = WorkspaceMigrationIT.connection(database);
                 Statement s = connection.createStatement()) {
                s.execute("UPDATE log_group_comments SET author_user_id = NULL");
                s.execute("DROP INDEX idx_log_group_events_actor_user");
                // A killed run leaves no entry; after an SQL error `flyway repair` removes the failed one.
                s.execute("DELETE FROM flyway_schema_history WHERE version = '31'");
            }
            WorkspaceMigrationIT.migrate(database, "31");
            try (Connection connection = WorkspaceMigrationIT.connection(database);
                 Statement s = connection.createStatement()) {
                assertThat(idOf(s, COLUMNS.get(2), "ayse")).isNotNull();
                assertThat(number(s, "SELECT count(*) FROM pg_class WHERE relname = 'idx_log_group_events_actor_user'"))
                        .isEqualTo(1);
            }
        } finally {
            WorkspaceMigrationIT.dropDatabase(database);
        }
    }

    private interface Check {
        void on(Statement statement) throws SQLException;
    }

    private static void withMigratedData(Check check) throws SQLException {
        String database = migratedDatabase();
        try (Connection connection = WorkspaceMigrationIT.connection(database);
             Statement statement = connection.createStatement()) {
            check.on(statement);
        } finally {
            WorkspaceMigrationIT.dropDatabase(database);
        }
    }

    private static String migratedDatabase() throws SQLException {
        String database = WorkspaceMigrationIT.createDatabase();
        WorkspaceMigrationIT.migrate(database, "30");
        try (Connection connection = WorkspaceMigrationIT.connection(database);
             Statement s = connection.createStatement()) {
            s.execute("INSERT INTO users (username, password, created_at) VALUES ('ayse', 'x', '2024-01-01'), "
                    + "('no-date', 'x', NULL), ('reused', 'x', '2026-01-01')");
            for (String name : List.of("ayse", "Ayse", "no-date", "gone", "reused")) {
                insertRowsOf(s, name);
            }
            s.execute("INSERT INTO log_group_events (group_id, type) SELECT min(id), 'CREATED' FROM log_groups");
        }
        WorkspaceMigrationIT.migrate(database, "31");
        return database;
    }

    /** What this person did in 2025, before V31. */
    private static void insertRowsOf(Statement s, String name) throws SQLException {
        String at = "'2025-06-01'";
        s.execute("INSERT INTO log_groups (fingerprint, severity, assignee, assigned_at, resolved_by, resolved_at) VALUES ('fp-"
                + name + "', 'ERROR', '" + name + "', " + at + ", '" + name + "', " + at + ")");
        s.execute("INSERT INTO log_group_comments (group_id, author, body, created_at) SELECT id, '" + name
                + "', 'comment', " + at + " FROM log_groups WHERE fingerprint = 'fp-" + name + "'");
        s.execute("INSERT INTO log_group_events (group_id, type, actor, created_at) SELECT id, 'COMMENTED', '" + name
                + "', " + at + " FROM log_groups WHERE fingerprint = 'fp-" + name + "'");
        s.execute("INSERT INTO alarm_rules (name, type, severity, pattern, created_by, created_at) VALUES ('rule', 'PATTERN', "
                + "'ERROR', 'x', '" + name + "', " + at + ")");
        s.execute("INSERT INTO api_keys (name, prefix, secret_hash, scopes, created_by, created_at) VALUES ('key', 'p-"
                + name + "', 'hash', '', '" + name + "', " + at + ")");
    }

    /** The stored id of the one row with this name. */
    private static Long idOf(Statement s, ActorColumn column, String name) throws SQLException {
        return number(s, "SELECT " + column.id() + " FROM " + column.table() + " WHERE " + column.name() + " = '" + name + "'");
    }

    private static Long number(Statement s, String sql) throws SQLException {
        try (var rs = s.executeQuery(sql)) {
            assertThat(rs.next()).as(sql).isTrue();
            long value = rs.getLong(1);
            return rs.wasNull() ? null : value;
        }
    }
}
