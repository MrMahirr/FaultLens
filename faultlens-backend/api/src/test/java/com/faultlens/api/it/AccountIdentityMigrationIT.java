package com.faultlens.api.it;

import static com.faultlens.api.it.WorkspaceMigrationIT.connection;
import static com.faultlens.api.it.WorkspaceMigrationIT.createDatabase;
import static com.faultlens.api.it.WorkspaceMigrationIT.dropDatabase;
import static com.faultlens.api.it.WorkspaceMigrationIT.migrate;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** V35 migration conflict checks, existing-user backfill and app-role grants (P11 / 12). */
class AccountIdentityMigrationIT extends AbstractIntegrationTest {
    private String database;

    @BeforeEach
    void atV34() throws SQLException {
        database = createDatabase();
        migrate(database, "34");
    }

    @AfterEach
    void drop() throws SQLException {
        dropDatabase(database);
    }

    @Test
    void stopsWithoutDeletingWhenLowerUsernamesConflict() throws SQLException {
        asOwner(s -> {
            s.execute("INSERT INTO users (username, password, role) VALUES ('Alice', 'x', 'VIEWER'), ('alice', 'x', 'VIEWER')");
        });
        long before = countAsOwner("users");

        assertThatThrownBy(() -> migrate(database, "35"))
                .isInstanceOf(FlywayException.class)
                .hasMessageContaining("Alice")
                .hasMessageContaining("alice");

        assertThat(countAsOwner("users")).isEqualTo(before);
        assertThat(countAsOwner("flyway_schema_history WHERE version = '35'")).isZero();
    }

    @Test
    void stopsWithoutDeletingWhenLowerEmailsConflict() throws SQLException {
        asOwner(s -> {
            s.execute("INSERT INTO users (username, password, email, role) VALUES "
                    + "('alice', 'x', 'Team@Example.com', 'VIEWER'), "
                    + "('bob', 'x', 'team@example.com', 'VIEWER')");
        });
        long before = countAsOwner("users");

        assertThatThrownBy(() -> migrate(database, "35"))
                .isInstanceOf(FlywayException.class)
                .hasMessageContaining("alice")
                .hasMessageContaining("bob")
                .hasMessageContaining("Team@Example.com")
                .hasMessageContaining("team@example.com");

        assertThat(countAsOwner("users")).isEqualTo(before);
        assertThat(countAsOwner("flyway_schema_history WHERE version = '35'")).isZero();
    }

    @Test
    void stopsWithoutDeletingWhenUsernameMatchesAnotherUsersEmail() throws SQLException {
        asOwner(s -> {
            s.execute("INSERT INTO users (username, password, email, role) VALUES "
                    + "('alice@corp.com', 'x', NULL, 'VIEWER'), "
                    + "('mallory', 'x', 'Alice@Corp.com', 'VIEWER')");
        });
        long before = countAsOwner("users");

        assertThatThrownBy(() -> migrate(database, "35"))
                .isInstanceOf(FlywayException.class)
                .hasMessageContaining("alice@corp.com")
                .hasMessageContaining("mallory")
                .hasMessageContaining("Alice@Corp.com");

        assertThat(countAsOwner("users")).isEqualTo(before);
        assertThat(countAsOwner("flyway_schema_history WHERE version = '35'")).isZero();
    }

    @Test
    void backfillsExistingUsersNormalizesBlankEmailsAndGrantsIdentityTables() throws SQLException {
        asOwner(s -> {
            s.execute("INSERT INTO workspaces (id, slug, name, type) VALUES (2, 'acme', 'Acme', 'COMPANY')");
            s.execute("INSERT INTO users (username, password, email, role, platform_admin, created_at) VALUES "
                    + "('owner-non-admin', 'x', '', 'EDITOR', FALSE, '2024-05-01T12:00:00Z'), "
                    + "('staff-blank-email', 'x', '   ', 'VIEWER', FALSE, '2024-06-01T10:00:00Z'), "
                    + "('staff-null-created', 'x', '  Staff@Example.com ', 'EDITOR', FALSE, NULL), "
                    + "('self@example.com', 'x', 'Self@Example.com', 'VIEWER', FALSE, '2024-07-01T00:00:00Z')");
            s.execute("INSERT INTO workspace_members (workspace_id, user_id, role) "
                    + "SELECT 2, id, 'OWNER' FROM users WHERE username = 'owner-non-admin'");
        });

        migrate(database, "35");

        Map<String, Map<String, Object>> byUsername = new HashMap<>();
        asOwner(s -> {
            try (var rs = s.executeQuery("""
                    SELECT username, email, created_at, activated_at, email_verified_at, locale, managed_by_workspace_id
                      FROM users""")) {
                while (rs.next()) {
                    Map<String, Object> row = new HashMap<>();
                    row.put("email", rs.getString("email"));
                    row.put("created_at", rs.getTimestamp("created_at"));
                    row.put("activated_at", rs.getTimestamp("activated_at"));
                    row.put("email_verified_at", rs.getTimestamp("email_verified_at"));
                    row.put("locale", rs.getString("locale"));
                    row.put("managed_by_workspace_id", rs.getObject("managed_by_workspace_id"));
                    byUsername.put(rs.getString("username"), row);
                }
            }

            // Unique indexes prevent case-insensitive username/email duplicates while allowing NULL emails.
            assertThatThrownBy(() -> s.execute("INSERT INTO users (username, password, role) VALUES ('ADMIN', 'x', 'VIEWER')"))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> s.execute("INSERT INTO users (username, password, email, role) "
                    + "VALUES ('other', 'x', 'staff@example.com', 'VIEWER')"))
                    .isInstanceOf(SQLException.class);

            // Passwordless user allowed.
            s.execute("INSERT INTO users (username, password, email, role) VALUES ('google-only', NULL, NULL, 'VIEWER')");
        });

        // admin: platform_admin & workspace 1 owner -> managed_by_workspace_id NULL, activated_at = created_at
        assertThat(byUsername.get("admin").get("activated_at"))
                .isNotNull()
                .isEqualTo(byUsername.get("admin").get("created_at"));
        assertThat(byUsername.get("admin").get("email_verified_at")).isNull();
        assertThat(byUsername.get("admin").get("locale")).isEqualTo("tr");
        assertThat(byUsername.get("admin").get("managed_by_workspace_id")).isNull();

        // owner-non-admin: workspace 2 OWNER -> managed_by_workspace_id NULL, empty email -> NULL
        assertThat(byUsername.get("owner-non-admin").get("email")).isNull();
        assertThat(((Timestamp) byUsername.get("owner-non-admin").get("activated_at")).toInstant())
                .isEqualTo(Instant.parse("2024-05-01T12:00:00Z"));
        assertThat(byUsername.get("owner-non-admin").get("email_verified_at")).isNull();
        assertThat(byUsername.get("owner-non-admin").get("managed_by_workspace_id")).isNull();

        // staff-blank-email: whitespace email -> NULL, managed_by_workspace_id = 1
        assertThat(byUsername.get("staff-blank-email").get("email")).isNull();
        assertThat(((Timestamp) byUsername.get("staff-blank-email").get("activated_at")).toInstant())
                .isEqualTo(Instant.parse("2024-06-01T10:00:00Z"));
        assertThat(byUsername.get("staff-blank-email").get("email_verified_at")).isNull();
        assertThat(byUsername.get("staff-blank-email").get("managed_by_workspace_id")).isEqualTo(1L);

        // staff-null-created: email trimmed, activated_at populated even when created_at was NULL, managed_by = 1
        assertThat(byUsername.get("staff-null-created").get("email")).isEqualTo("Staff@Example.com");
        assertThat(byUsername.get("staff-null-created").get("activated_at")).isNotNull();
        assertThat(byUsername.get("staff-null-created").get("email_verified_at")).isNull();
        assertThat(byUsername.get("staff-null-created").get("managed_by_workspace_id")).isEqualTo(1L);

        // Restricted application role can CRUD user_identities and auth_tokens, and table constraints hold.
        asApplication(s -> {
            long userId;
            try (var rs = s.executeQuery("SELECT id FROM users WHERE username = 'google-only'")) {
                rs.next();
                userId = rs.getLong(1);
            }
            s.execute("INSERT INTO user_identities (user_id, provider, subject, email) "
                    + "VALUES (" + userId + ", 'google', 'sub-1', 'g@example.com')");
            assertThatThrownBy(() -> s.execute("INSERT INTO user_identities (user_id, provider, subject, email) "
                    + "VALUES (" + userId + ", 'google', 'sub-2', 'g@example.com')"))
                    .isInstanceOf(SQLException.class);
            s.execute("UPDATE user_identities SET email = 'g2@example.com' WHERE user_id = " + userId);
            s.execute("DELETE FROM user_identities WHERE user_id = " + userId);

            s.execute("INSERT INTO auth_tokens (user_id, type, token_hash, expires_at) "
                    + "VALUES (" + userId + ", 'EMAIL_VERIFY', repeat('a', 64), now() + interval '1 day')");
            assertThatThrownBy(() -> s.execute("INSERT INTO auth_tokens (user_id, type, token_hash, expires_at) "
                    + "VALUES (" + userId + ", 'INVALID', repeat('b', 64), now() + interval '1 day')"))
                    .isInstanceOf(SQLException.class);
            s.execute("UPDATE auth_tokens SET used_at = now() WHERE user_id = " + userId);
            s.execute("DELETE FROM auth_tokens WHERE user_id = " + userId);
        });
    }

    private interface Work {
        void on(Statement statement) throws SQLException;
    }

    private void asOwner(Work work) throws SQLException {
        try (Connection connection = connection(database); Statement statement = connection.createStatement()) {
            work.on(statement);
        }
    }

    private void asApplication(Work work) throws SQLException {
        try (Connection connection = DriverManager.getConnection(
                WorkspaceMigrationIT.databaseUrl(database), APP_ROLE, APP_ROLE_PASSWORD);
             Statement statement = connection.createStatement()) {
            work.on(statement);
        }
    }

    private long countAsOwner(String from) throws SQLException {
        final long[] result = new long[1];
        asOwner(s -> {
            try (var rs = s.executeQuery("SELECT count(*) FROM " + from)) {
                rs.next();
                result[0] = rs.getLong(1);
            }
        });
        return result[0];
    }
}
