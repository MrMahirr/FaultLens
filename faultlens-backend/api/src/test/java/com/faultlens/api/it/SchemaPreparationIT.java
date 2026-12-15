package com.faultlens.api.it;

import static com.faultlens.api.it.WorkspaceMigrationIT.adminConnection;
import static com.faultlens.api.it.WorkspaceMigrationIT.connection;
import static com.faultlens.api.it.WorkspaceMigrationIT.createDatabase;
import static com.faultlens.api.it.WorkspaceMigrationIT.databaseUrl;
import static com.faultlens.api.it.WorkspaceMigrationIT.dropDatabase;
import static com.faultlens.api.it.WorkspaceMigrationIT.migrate;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.faultlens.api.config.DatabaseLockCheck;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * Databases whose schema rights are not those of a new PostgreSQL 18, with an owner who is no superuser
 * (P11 / 8). V32 changes rights on the schema: what it cannot do must be found before the first
 * migration, because after V28 there is no way back to the old version.
 */
class SchemaPreparationIT extends AbstractIntegrationTest {
    private static final String OWNER_NAME = "preparation-it owner"; // needs quotes
    private static final String PASSWORD = "x";

    private String database;

    /** Version 26, the last one before P11. */
    @BeforeEach
    void installation() throws SQLException {
        database = createDatabase();
        asSuperuser("CREATE ROLE \"" + OWNER_NAME + "\" LOGIN PASSWORD '" + PASSWORD + "'",
                "ALTER DATABASE " + database + " OWNER TO \"" + OWNER_NAME + "\"");
        migrateTo("26");
    }

    @AfterEach
    void drop() throws SQLException {
        dropDatabase(database);
        try (Connection connection = adminConnection(); Statement statement = connection.createStatement()) {
            statement.execute("DROP ROLE \"" + OWNER_NAME + "\"");
        }
    }

    @Test
    void anOwnerWithoutSuperuserRightsCanUpgrade() {
        prepare();
        migrateTo("32");
        theLockWorks();
    }

    /** "public" belongs to the first superuser and everybody may create objects: PostgreSQL 14 and older. */
    @Test
    void aDatabaseFromAnOldPostgresIsRefusedWithTheStatementsThatPrepareIt() throws SQLException {
        asSuperuser("ALTER SCHEMA public OWNER TO " + POSTGRES.getUsername(), "GRANT CREATE ON SCHEMA public TO PUBLIC");

        assertThatCode(check()::requireSchemaOwner).doesNotThrowAnyException();
        String statements = refusal();
        assertThat(statements).isEqualTo("GRANT USAGE, CREATE ON SCHEMA public TO \"" + OWNER_NAME + "\"; "
                + "REVOKE CREATE ON SCHEMA public FROM PUBLIC;");
        // Only the second one is the obvious fix, and takes the right from the migrations as well.
        asSuperuser("REVOKE CREATE ON SCHEMA public FROM PUBLIC");
        assertThatThrownBy(check()::requireSchemaOwner).hasMessageContaining("may not create tables");

        asSuperuser("GRANT CREATE ON SCHEMA public TO PUBLIC", statements);
        prepare();
        migrateTo("32");
        theLockWorks();
    }

    /** REVOKE ALL ON SCHEMA public FROM PUBLIC: V32 has to give the role the right to use the schema. */
    @Test
    void aHardenedDatabaseGetsTheRightToUseTheSchema() throws SQLException {
        asSuperuser("REVOKE ALL ON SCHEMA public FROM PUBLIC");

        prepare();
        migrateTo("32");
        theLockWorks();

        asSuperuser("REVOKE USAGE ON SCHEMA public FROM " + APP_ROLE);
        assertThatThrownBy(check()::requireLockInForce).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("'" + APP_ROLE + "' of the application may not use the schema public");
    }

    @Test
    void aHardenedSchemaOfSomebodyElseIsRefused() throws SQLException {
        asSuperuser("ALTER SCHEMA public OWNER TO " + POSTGRES.getUsername(), "REVOKE ALL ON SCHEMA public FROM PUBLIC",
                "GRANT USAGE, CREATE ON SCHEMA public TO \"" + OWNER_NAME + "\"");

        String statements = refusal();
        assertThat(statements).isEqualTo("GRANT USAGE ON SCHEMA public TO " + APP_ROLE + ";");

        asSuperuser(statements);
        prepare();
        migrateTo("32");
        theLockWorks();
    }

    /** PostgreSQL prefers a schema with the name of the user, so the tables are there and not in public. */
    @Test
    void tablesInASchemaTheRoleDoesNotLookInAreFoundBeforeTheMigrations() throws SQLException {
        dropDatabase(database);
        database = createDatabase();
        asSuperuser("CREATE SCHEMA \"" + OWNER_NAME + "\" AUTHORIZATION \"" + OWNER_NAME + "\"",
                "CREATE EXTENSION IF NOT EXISTS pg_trgm");
        migrateTo("26");

        String setting = "ALTER ROLE " + APP_ROLE + " IN DATABASE " + database + " SET search_path = \"" + OWNER_NAME + "\"";
        assertThatThrownBy(() -> check().requirePreparedSchema(APP_ROLE)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("would not find the tables in the schema " + OWNER_NAME)
                .hasMessageContaining("Run once: " + setting + ";");

        // The role may not use the schema yet, so public would still be its current one here.
        asSuperuser(setting + ", public");
        prepare();
        new JdbcTemplate(application()).execute(setting); // the role may do this itself
        prepare();
        migrateTo("32");
        theLockWorks();
    }

    @Test
    void aMissingRoleIsFoundBeforeTheMigrations() {
        assertThatThrownBy(() -> check().requirePreparedSchema("nobody_app")).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("role nobody_app is missing").hasMessageContaining("deploy/APP_ROLE.md");
    }

    /** Everything that is checked before the migrations. */
    private void prepare() {
        assertThatCode(() -> {
            check().requireSchemaOwner();
            check().requireRestrictedApplicationRole();
            check().requirePreparedSchema(APP_ROLE);
        }).doesNotThrowAnyException();
    }

    /** The SQL between "superuser: " and the pointer to the manual. */
    private String refusal() {
        Throwable refused = catchThrowable(() -> check().requirePreparedSchema(APP_ROLE));
        assertThat(refused).isInstanceOf(IllegalStateException.class).hasMessageContaining("deploy/APP_ROLE.md");
        return refused.getMessage().replaceFirst("(?s).*superuser: ", "").replaceFirst(" See deploy.*", "");
    }

    private void theLockWorks() {
        assertThatCode(() -> {
            check().requireSchemaOwner();
            check().requireRestrictedApplicationRole();
            check().requireLockInForce();
        }).doesNotThrowAnyException();
        JdbcTemplate app = new JdbcTemplate(application());
        assertThat(app.queryForObject("select count(*) from log_entries_scoped", Long.class)).isZero();
        assertThatThrownBy(() -> app.execute("create table mine (id int)")).hasStackTraceContaining("permission denied for schema");
    }

    private DatabaseLockCheck check() {
        return new DatabaseLockCheck(application(), new DriverManagerDataSource(databaseUrl(database), OWNER_NAME, PASSWORD), false);
    }

    private DriverManagerDataSource application() {
        return new DriverManagerDataSource(databaseUrl(database), APP_ROLE, APP_ROLE_PASSWORD);
    }

    private void migrateTo(String version) {
        migrate(database, version, OWNER_NAME, PASSWORD);
    }

    private void asSuperuser(String... statements) throws SQLException {
        try (Connection connection = connection(database); Statement statement = connection.createStatement()) {
            for (String sql : statements) {
                statement.execute(sql);
            }
        }
    }
}
