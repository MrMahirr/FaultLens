package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.faultlens.api.config.DatabaseLockCheck;
import com.faultlens.api.config.DatabaseLockConfig;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** A database user that could bypass the lock stops the application at its start (P11 / 8). */
@ExtendWith(OutputCaptureExtension.class)
class DatabaseLockCheckIT extends AbstractIntegrationTest {
    private static final String ROLE = "lock_check_it";
    private static final String HELP = "see deploy/APP_ROLE.md";

    private final JdbcTemplate owner = ownerJdbc();
    @Autowired
    private DataSource application;

    @BeforeEach
    void createRole() {
        owner.execute("CREATE ROLE " + ROLE + " LOGIN PASSWORD 'x'");
    }

    @AfterEach
    void dropRole() {
        owner.execute("DROP OWNED BY " + ROLE);
        owner.execute("DROP ROLE " + ROLE);
    }

    @Test
    void theRestrictedRoleIsAccepted() {
        assertThatCode(() -> check(application)).doesNotThrowAnyException();
        assertThatCode(() -> check(connection(ROLE, "x"))).doesNotThrowAnyException();
    }

    @Test
    void theOwnersCredentialsAreRefused() {
        assertThatThrownBy(() -> check(connection(POSTGRES.getUsername(), POSTGRES.getPassword())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("'" + POSTGRES.getUsername() + "' of the application is a superuser").hasMessageContaining(HELP);
    }

    @Test
    void everyOtherWayAroundTheLockIsRefused() {
        refusedWith("ALTER ROLE " + ROLE + " BYPASSRLS", "has BYPASSRLS", "ALTER ROLE " + ROLE + " NOBYPASSRLS");
        // An owner without superuser rights, as managed databases have one.
        owner.execute("CREATE TABLE lock_check_it_table (id int)");
        try {
            refusedWith("ALTER TABLE lock_check_it_table OWNER TO " + ROLE, "owns tables of the schema",
                    "ALTER TABLE lock_check_it_table OWNER TO CURRENT_USER");
        } finally {
            owner.execute("DROP TABLE lock_check_it_table");
        }
        // A member can switch to the role with SET ROLE, or has its rights anyway.
        refusedWith("GRANT " + POSTGRES.getUsername() + " TO " + ROLE, "is a superuser", "REVOKE " + POSTGRES.getUsername() + " FROM " + ROLE);
        refusedWith("ALTER SCHEMA public OWNER TO " + ROLE, "owns the schema or the database", "ALTER SCHEMA public OWNER TO pg_database_owner");
        String database = owner.queryForObject("SELECT current_database()", String.class);
        refusedWith("ALTER DATABASE " + database + " OWNER TO " + ROLE, "owns the schema or the database",
                "ALTER DATABASE " + database + " OWNER TO " + POSTGRES.getUsername());
        refusedWith("GRANT pg_read_all_data TO " + ROLE, "has rights on log_entries itself", "REVOKE pg_read_all_data FROM " + ROLE);
        // What "GRANT ... ON ALL TABLES" does: the partitions have no policy.
        String partition = owner.queryForObject("SELECT min(inhrelid::regclass::text) FROM pg_inherits "
                + "WHERE inhparent = 'log_entries'::regclass", String.class);
        for (String table : new String[] {"log_entries", partition}) {
            for (String right : new String[] {"SELECT", "SELECT (message)", "TRUNCATE"}) {
                refusedWith("GRANT " + right + " ON " + table + " TO " + ROLE, "has rights on log_entries itself",
                        "REVOKE ALL ON " + table + " FROM " + ROLE);
            }
        }
        // Reachable only with SET ROLE: its rights are not inherited.
        owner.execute("CREATE ROLE lock_check_it_reader");
        try {
            owner.execute("GRANT SELECT ON log_entries TO lock_check_it_reader");
            refusedWith("GRANT lock_check_it_reader TO " + ROLE + " WITH INHERIT FALSE, SET TRUE", "has rights on log_entries itself",
                    "REVOKE lock_check_it_reader FROM " + ROLE);
        } finally {
            owner.execute("DROP OWNED BY lock_check_it_reader");
            owner.execute("DROP ROLE lock_check_it_reader");
        }
        assertThatCode(() -> check(connection(ROLE, "x"))).as("all taken back").doesNotThrowAnyException();
    }

    private void refusedWith(String change, String reason, String undo) {
        owner.execute(change);
        try {
            assertThatThrownBy(() -> check(connection(ROLE, "x"))).as(change).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("'" + ROLE + "'").hasMessageContaining(reason).hasMessageContaining(HELP);
        } finally {
            owner.execute(undo);
        }
    }

    @Test
    void theOptOutOnlyWarns(CapturedOutput output) {
        DataSource asOwner = connection(POSTGRES.getUsername(), POSTGRES.getPassword());
        DatabaseLockCheck check = new DatabaseLockCheck(asOwner, asOwner, true);
        check.requireRestrictedApplicationRole();
        check.requireLockInForce();

        assertThat(output).contains("is a superuser").contains("DB_ALLOW_LOCK_BYPASS=true");
    }

    @Test
    void aMissingRoleOrAWrongPasswordIsExplained() {
        assertThatThrownBy(() -> check(connection(APP_ROLE, "wrong"))).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DB_USER").hasMessageContaining(HELP);
    }

    /** After the migrations: a table whose policy does not work any more. */
    @Test
    void aTableWithoutItsPolicyIsRefused() {
        DatabaseLockCheck check = new DatabaseLockCheck(application, owner.getDataSource(), false);
        assertThatCode(check::requireLockInForce).doesNotThrowAnyException();
        owner.execute("ALTER TABLE alarms DISABLE ROW LEVEL SECURITY");
        try {
            assertThatThrownBy(check::requireLockInForce).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("sees the rows of all projects in alarms, where row level security is off");
        } finally {
            owner.execute("ALTER TABLE alarms ENABLE ROW LEVEL SECURITY");
        }
    }

    /** DB_OWNER_USER was not set, so the migrations would fall back to the restricted role. */
    @Test
    void migrationsDoNotStartAsTheRestrictedRole() {
        assertThatCode(() -> new DatabaseLockCheck(application, owner.getDataSource(), false).requireSchemaOwner())
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> new DatabaseLockCheck(application, application, false).requireSchemaOwner())
                .hasMessageContaining("'" + APP_ROLE + "' for migrations").hasMessageContaining("may not create tables");
        // Somebody else who may create tables, but has no say over the existing ones.
        owner.execute("GRANT CREATE ON SCHEMA public TO " + ROLE);
        assertThatThrownBy(() -> new DatabaseLockCheck(application, connection(ROLE, "x"), false).requireSchemaOwner())
                .hasMessageContaining("does not own the table log_entries");
    }

    /** Also without Flyway, as here; that a refusal comes before the migrations is in DatabaseLockConfigTest. */
    @Test
    void theApplicationDoesNotStartWithTheOwnersCredentials() {
        DataSource asOwner = connection(POSTGRES.getUsername(), POSTGRES.getPassword());
        start(asOwner, asOwner).run(context ->
                assertThat(context).hasFailed().getFailure().hasStackTraceContaining("is a superuser"));
        start(application, application).run(context ->
                assertThat(context).hasFailed().getFailure().hasStackTraceContaining("may not create tables"));
        start(application, asOwner).run(context -> assertThat(context).hasNotFailed());
    }

    private static ApplicationContextRunner start(DataSource application, DataSource maintenance) {
        return new ApplicationContextRunner().withBean(DataSource.class, () -> application)
                .withBean("maintenance", DataSource.class, () -> maintenance,
                        definition -> ((AbstractBeanDefinition) definition).setDefaultCandidate(false))
                .withBean(DatabaseLockCheck.class).withUserConfiguration(DatabaseLockConfig.class);
    }

    private void check(DataSource dataSource) {
        new DatabaseLockCheck(dataSource, owner.getDataSource(), false).requireRestrictedApplicationRole();
    }

    private static DataSource connection(String user, String password) {
        return new DriverManagerDataSource(POSTGRES.getJdbcUrl(), user, password);
    }
}
