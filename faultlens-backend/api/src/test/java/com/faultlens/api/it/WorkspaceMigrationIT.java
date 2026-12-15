package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.flywaydb.database.postgresql.PostgreSQLConfigurationExtension;
import org.junit.jupiter.api.Test;

/** Runs historical migrations in isolated databases on the shared PostgreSQL container. */
class WorkspaceMigrationIT extends AbstractIntegrationTest {
    @Test
    void existingUsersKeepTheirAccess() throws Exception {
        String database = createDatabase();
        try {
            migrate(database, "26");
            try (Connection connection = connection(database); Statement statement = connection.createStatement()) {
                statement.execute("DELETE FROM users WHERE username='admin'");
                statement.execute("INSERT INTO users (username,password,role,created_at) VALUES "
                        + "('null-date-admin','x','ADMIN',NULL),('newer-admin','x','ADMIN','2021-01-01'),"
                        + "('first-admin','x','ADMIN','2020-01-01'),"
                        + "('editor-user','x','EDITOR','2022-01-01'),('viewer-user','x','VIEWER','2023-01-01')");
            }
            migrate(database, "27");
            try (Connection connection = connection(database); Statement statement = connection.createStatement()) {
                var roles = statement.executeQuery("SELECT u.username, u.platform_admin, wm.role, pm.role "
                        + "FROM users u JOIN workspace_members wm ON wm.user_id=u.id "
                        + "LEFT JOIN project_members pm ON pm.user_id=u.id ORDER BY u.username");
                assertThat(roles.next()).isTrue();
                assertThat(roles.getString(1)).isEqualTo("editor-user");
                assertThat(roles.getBoolean(2)).isFalse();
                assertThat(roles.getString(3)).isEqualTo("MEMBER");
                assertThat(roles.getString(4)).isEqualTo("EDITOR");
                assertThat(roles.next()).isTrue();
                assertThat(roles.getString(1)).isEqualTo("first-admin");
                assertThat(roles.getBoolean(2)).isTrue();
                assertThat(roles.getString(3)).isEqualTo("OWNER");
                assertThat(roles.getString(4)).isNull();
                assertThat(roles.next()).isTrue();
                assertThat(roles.getString(1)).isEqualTo("newer-admin");
                assertThat(roles.getBoolean(2)).isTrue();
                assertThat(roles.getString(3)).isEqualTo("ADMIN");
                assertThat(roles.getString(4)).isNull();
                assertThat(roles.next()).isTrue();
                assertThat(roles.getString(1)).isEqualTo("null-date-admin");
                assertThat(roles.getBoolean(2)).isTrue();
                assertThat(roles.getString(3)).isEqualTo("ADMIN");
                assertThat(roles.getString(4)).isNull();
                assertThat(roles.next()).isTrue();
                assertThat(roles.getString(1)).isEqualTo("viewer-user");
                assertThat(roles.getBoolean(2)).isFalse();
                assertThat(roles.getString(3)).isEqualTo("MEMBER");
                assertThat(roles.getString(4)).isEqualTo("VIEWER");
                assertThat(roles.next()).isFalse();
                everyWorkspaceHasAnOwner(statement);

                statement.execute("INSERT INTO workspaces (slug,name,type) VALUES ('next-space','Next','PERSONAL')");
                statement.execute("INSERT INTO projects (workspace_id,slug,name) VALUES (1,'next-project','Next')");
                var ids = statement.executeQuery("SELECT (SELECT max(id) FROM workspaces),(SELECT max(id) FROM projects)");
                ids.next();
                assertThat(ids.getLong(1)).isGreaterThan(1);
                assertThat(ids.getLong(2)).isGreaterThan(1);

                assertThatThrownBy(() -> statement.execute(
                        "INSERT INTO workspaces (slug,name,type) VALUES ('Bad_slug','Bad','PERSONAL')"))
                        .isInstanceOf(SQLException.class);
                assertThatThrownBy(() -> statement.execute(
                        "INSERT INTO projects (workspace_id,slug,name) VALUES (1,'Bad_slug','Bad')"))
                        .isInstanceOf(SQLException.class);
            }
        } finally {
            dropDatabase(database);
        }
    }

    @Test
    void migrationWithoutAdminKeepsEditorAndViewerMemberships() throws Exception {
        String database = createDatabase();
        try {
            migrate(database, "26");
            try (Connection connection = connection(database); Statement statement = connection.createStatement()) {
                statement.execute("DELETE FROM users");
                statement.execute("INSERT INTO users (username,password,role) VALUES "
                        + "('editor-user','x','EDITOR'),('viewer-user','x','VIEWER')");
            }
            migrate(database, "27");
            try (Connection connection = connection(database); Statement statement = connection.createStatement()) {
                var members = statement.executeQuery("SELECT u.username, wm.role, pm.role, u.platform_admin "
                        + "FROM users u JOIN workspace_members wm ON wm.user_id=u.id "
                        + "LEFT JOIN project_members pm ON pm.user_id=u.id ORDER BY u.username");
                assertThat(members.next()).isTrue();
                assertThat(members.getString(1)).isEqualTo("editor-user");
                assertThat(members.getString(2)).isEqualTo("MEMBER");
                assertThat(members.getString(3)).isEqualTo("EDITOR");
                assertThat(members.getBoolean(4)).isFalse();
                assertThat(members.next()).isTrue();
                assertThat(members.getString(1)).isEqualTo("viewer-user");
                assertThat(members.getString(2)).isEqualTo("MEMBER");
                assertThat(members.getString(3)).isEqualTo("VIEWER");
                assertThat(members.getBoolean(4)).isFalse();
                assertThat(members.next()).isFalse();

                var defaults = statement.executeQuery("SELECT "
                        + "(SELECT count(*) FROM workspaces WHERE id=1 AND slug='default'), "
                        + "(SELECT count(*) FROM projects WHERE id=1 AND workspace_id=1 AND slug='default'), "
                        + "(SELECT count(*) FROM workspace_members WHERE role='OWNER')");
                defaults.next();
                assertThat(defaults.getInt(1)).isEqualTo(1);
                assertThat(defaults.getInt(2)).isEqualTo(1);
                assertThat(defaults.getInt(3)).isZero();
            }
        } finally {
            dropDatabase(database);
        }
    }

    private static void everyWorkspaceHasAnOwner(Statement statement) throws SQLException {
        var ownerCount = statement.executeQuery("SELECT count(*) FROM workspace_members WHERE workspace_id=1 AND role='OWNER'");
        ownerCount.next();
        assertThat(ownerCount.getInt(1)).isEqualTo(1);
        var owner = statement.executeQuery("SELECT user_id FROM workspace_members WHERE workspace_id=1 AND role='OWNER'");
        owner.next();
        long ownerId = owner.getLong(1);
        var oldestAdmin = statement.executeQuery("SELECT id FROM users WHERE role='ADMIN' "
                + "ORDER BY created_at ASC NULLS LAST, id ASC LIMIT 1");
        oldestAdmin.next();
        assertThat(ownerId).isEqualTo(oldestAdmin.getLong(1));
    }

    static String createDatabase() throws SQLException {
        String database = "workspace_it_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection connection = adminConnection(); Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + database);
        }
        return database;
    }

    static void dropDatabase(String database) throws SQLException {
        try (Connection connection = adminConnection(); Statement statement = connection.createStatement()) {
            statement.execute("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
        }
    }

    static Connection adminConnection() throws SQLException {
        return DriverManager.getConnection(databaseUrl("postgres"), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    static Connection connection(String database) throws SQLException {
        return DriverManager.getConnection(databaseUrl(database), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    static String databaseUrl(String database) {
        String jdbcUrl = POSTGRES.getJdbcUrl();
        return jdbcUrl.substring(0, jdbcUrl.lastIndexOf('/') + 1) + database;
    }

    static void migrate(String database, String target) {
        migrate(database, target, POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    static void migrate(String database, String target, String user, String password) {
        FluentConfiguration configuration = Flyway.configure()
                .dataSource(databaseUrl(database), user, password)
                .locations("classpath:db/migration")
                .placeholders(Map.of("app_role", APP_ROLE))
                .target(target);
        configuration.getConfigurationExtension(PostgreSQLConfigurationExtension.class).setTransactionalLock(false);
        configuration.load().migrate();
    }
}
