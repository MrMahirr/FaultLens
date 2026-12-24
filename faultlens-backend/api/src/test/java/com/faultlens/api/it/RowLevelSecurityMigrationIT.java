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
import java.util.List;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** V32 on an installation with data of two projects (P11 / 8). */
class RowLevelSecurityMigrationIT extends AbstractIntegrationTest {
    private static final List<String> TABLES = List.of("log_sources", "log_groups", "alarms", "deployments", "log_entries");

    private String database;

    /** At V31, with two rows in the default project and one in a second project, per table. */
    @BeforeEach
    void installation() throws SQLException {
        database = createDatabase();
        migrate(database, "31");
        asOwner(s -> {
            s.execute("INSERT INTO workspaces (slug, name, type) VALUES ('second-space', 'Second', 'COMPANY')");
            s.execute("INSERT INTO projects (workspace_id, slug, name) VALUES (2, 'second-project', 'Second')");
            for (String ids : List.of("1, 1", "1, 1", "2, 2")) {
                s.execute("INSERT INTO log_sources (name, type, workspace_id, project_id) VALUES ('s', 'HTTP', " + ids + ")");
                s.execute("INSERT INTO log_groups (fingerprint, severity, workspace_id, project_id) "
                        + "VALUES (gen_random_uuid()::text, 'INFO', " + ids + ")");
                s.execute("INSERT INTO alarms (rule_name, severity, status, triggered_at, workspace_id, project_id) "
                        + "VALUES ('r', 'INFO', 'ACTIVE', now(), " + ids + ")");
                s.execute("INSERT INTO deployments (service_name, deployed_at, workspace_id, project_id) "
                        + "VALUES ('svc', now(), " + ids + ")");
                s.execute("INSERT INTO log_entries (severity, message, timestamp, workspace_id, project_id) "
                        + "VALUES ('INFO', 'm', '2001-01-01', " + ids + ")");
            }
        });
    }

    @AfterEach
    void drop() throws SQLException {
        dropDatabase(database);
    }

    @Test
    void existingRowsStayAndBelongToTheirProject() throws SQLException {
        migrate(database, "32");

        asOwner(s -> {
            for (String table : TABLES) {
                assertThat(count(s, table)).as("%s for the owner", table).isEqualTo(3);
            }
            s.execute("SELECT faultlens_ensure_log_partitions('2099-01-01', '2099-01-01')");
        });
        asApplication(s -> {
            for (String table : TABLES) {
                String relation = table.equals("log_entries") ? "log_entries_scoped" : table;
                s.execute("SELECT set_config('app.workspace_id', '2', false), set_config('app.project_id', '2', false)");
                assertThat(count(s, relation)).as(relation).isEqualTo(1);
                s.execute("SELECT set_config('app.workspace_id', '', false), set_config('app.project_id', '', false)");
                assertThat(count(s, relation)).as("%s without a project", relation).isZero();
            }
            assertThatThrownBy(() -> count(s, "log_entries")).hasMessageContaining("permission denied");
            assertThatThrownBy(() -> count(s, "log_entries_20990101")).hasMessageContaining("permission denied");
        });
    }

    /** What an old version does that still relies on the default 1: it fails instead of guessing. */
    @Test
    void rowsWithoutIdsAreNoLongerPutIntoTheDefaultProject() throws SQLException {
        String insert = "INSERT INTO log_entries (severity, message, timestamp) VALUES ('INFO', 'x', '2001-01-01')";
        asOwner(s -> s.execute(insert));
        migrate(database, "32");
        asOwner(s -> {
            assertThatThrownBy(() -> s.execute(insert)).hasMessageContaining("not-null constraint");
            assertThatThrownBy(() -> s.execute("INSERT INTO log_sources (name, type) VALUES ('s', 'HTTP')"))
                    .hasMessageContaining("not-null constraint");
        });
    }

    /** The role belongs to the whole server, so the missing one is another name. */
    @Test
    void withoutTheRoleNothingIsChanged() throws SQLException {
        Flyway withoutRole = Flyway.configure()
                .dataSource(WorkspaceMigrationIT.databaseUrl(database), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration").placeholders(Map.of("app_role", "nobody_app")).target("32").load();

        assertThatThrownBy(withoutRole::migrate).isInstanceOf(FlywayException.class)
                .hasMessageContaining("nobody_app role is missing, see deploy/APP_ROLE.md");

        asOwner(s -> {
            assertThat(count(s, "pg_policy")).isZero();
            assertThat(count(s, "pg_class WHERE relname = 'log_entries_scoped'")).isZero();
            assertThat(count(s, "flyway_schema_history WHERE version = '32'")).as("nothing to repair").isZero();
        });
        migrate(database, "32"); // the next start, with the role
        asOwner(s -> assertThat(count(s, "pg_policy")).isEqualTo(9));
    }

    /** Databases created before PostgreSQL 15 let everybody create objects in "public". */
    @Test
    void theRoleLosesTheRightToCreateObjects() throws SQLException {
        asOwner(s -> s.execute("GRANT CREATE ON SCHEMA public TO PUBLIC"));
        migrate(database, "32");
        asApplication(s -> assertThatThrownBy(() -> s.execute("CREATE TABLE mine (id int)"))
                .hasMessageContaining("permission denied for schema public"));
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
        try (Connection connection = DriverManager.getConnection(WorkspaceMigrationIT.databaseUrl(database), APP_ROLE, APP_ROLE_PASSWORD);
             Statement statement = connection.createStatement()) {
            work.on(statement);
        }
    }

    private static long count(Statement statement, String from) throws SQLException {
        try (var rs = statement.executeQuery("SELECT count(*) FROM " + from)) {
            rs.next();
            return rs.getLong(1);
        }
    }
}
