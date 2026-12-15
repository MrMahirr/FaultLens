package com.faultlens.api.config;

import javax.sql.DataSource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.stereotype.Component;

/**
 * Refuses to start when the application's database user could bypass the project separation of the
 * database (P11 / 8). PostgreSQL skips row level security for superusers, for roles with BYPASSRLS and
 * for the owner of a table, and reports nothing: with a wrong DB_USER everything would work and the
 * second lock would be off. {@code DB_ALLOW_LOCK_BYPASS=true} accepts that and logs a warning instead.
 *
 * <p>Everything that holds for a role also counts when the application's role is a member of it, however
 * the membership was granted. Not covered: a policy that was changed or added by hand, and functions or
 * views that run with the rights of their owner. The schema of the migrations has none but
 * log_entries_scoped, which RowLevelSecurityIT checks.
 *
 * <p>The catalog is read by the schema owner. Before V32 the application's role may not even have the
 * right to use the schema, and would then not see which one it is.
 */
@Slf4j
@Component
public class DatabaseLockCheck {
    private static final String HELP = "Set DB_USER / DB_PASS to the restricted role faultlens_app and "
            + "DB_OWNER_USER / DB_OWNER_PASS to the schema owner, see deploy/APP_ROLE.md";

    /** The application's role and all it can become; the only parameter is its name. */
    private static final String REACHABLE = """
            WITH reachable AS (SELECT r.* FROM pg_roles app, pg_roles r
                                WHERE app.rolname = ? AND pg_has_role(app.oid, r.oid, 'MEMBER')),
                 relations AS (SELECT * FROM pg_class
                                WHERE relnamespace = to_regnamespace(current_schema()) AND relkind IN ('r', 'p', 'v', 'm'))
            """;

    /** What is wrong with the role, or null. Works before the first migration as well: no tables, no owner. */
    private static final String BYPASS = REACHABLE + """
            SELECT CASE WHEN EXISTS (SELECT FROM reachable WHERE rolsuper) THEN 'is a superuser'
                        WHEN EXISTS (SELECT FROM reachable WHERE rolbypassrls) THEN 'has BYPASSRLS'
                        WHEN EXISTS (SELECT FROM relations JOIN reachable ON reachable.oid = relowner)
                            THEN 'owns tables of the schema'
                        WHEN EXISTS (SELECT FROM pg_namespace n JOIN reachable ON reachable.oid = nspowner
                                      WHERE nspname = current_schema())
                          OR EXISTS (SELECT FROM pg_database JOIN reachable ON reachable.oid = datdba
                                      WHERE datname = current_database())
                            THEN 'owns the schema or the database'
                        WHEN EXISTS (SELECT FROM relations c, reachable r
                                      WHERE (c.relname = 'log_entries' OR c.oid IN (
                                                SELECT inhrelid FROM pg_inherits WHERE inhparent = to_regclass('log_entries')))
                                        AND (has_any_column_privilege(r.oid, c.oid, 'SELECT, INSERT, UPDATE')
                                             OR has_table_privilege(r.oid, c.oid, 'DELETE, TRUNCATE')))
                            THEN 'has rights on log_entries itself, not only on log_entries_scoped'
                   END
            """;

    /**
     * Tables with a project id that the role can use without row level security. project_members says
     * who may use a project and is read to decide that (V32); log_entries is checked above.
     */
    private static final String UNPROTECTED = REACHABLE + """
            SELECT 'sees the rows of all projects in ' || string_agg(c.relname, ', ' ORDER BY c.relname)
                       || ', where row level security is off'
              FROM relations c
             WHERE c.relkind IN ('r', 'p') AND NOT c.relrowsecurity
               AND c.relname NOT IN ('project_members', 'log_entries') AND NOT c.relispartition
               AND EXISTS (SELECT FROM pg_attribute a WHERE a.attrelid = c.oid AND a.attname = 'project_id')
               AND EXISTS (SELECT FROM reachable r WHERE has_any_column_privilege(r.oid, c.oid, 'SELECT, INSERT, UPDATE')
                                                      OR has_table_privilege(r.oid, c.oid, 'DELETE, TRUNCATE'))
            """;

    private static final String NOT_AN_OWNER = """
            SELECT CASE WHEN current_schema() IS NULL THEN 'may not use the schema of the tables'
                        WHEN NOT has_schema_privilege(current_schema(), 'CREATE') THEN 'may not create tables'
                        WHEN EXISTS (SELECT FROM pg_class WHERE oid = to_regclass('log_entries')
                                                            AND NOT pg_has_role(relowner, 'USAGE'))
                            THEN 'does not own the table log_entries'
                   END
            """;

    /**
     * V32 gives the role the right to use the schema and takes the right to create objects away. Both
     * need the owner of the schema, which is another user in a database that comes from PostgreSQL 14
     * or older. The statements are then for a superuser; the first one because the migrations' user may
     * have its own right only through PUBLIC. The only parameter is the name of the role.
     */
    private static final String SCHEMA_STATEMENTS = """
            WITH app AS (SELECT oid, rolname FROM pg_roles WHERE rolname = ?),
                 schema AS (SELECT *, pg_has_role(nspowner, 'USAGE') AS owned FROM pg_namespace WHERE nspname = current_schema()),
                 creators AS (SELECT DISTINCT CASE grantee WHEN 0 THEN 'PUBLIC' ELSE quote_ident(pg_get_userbyid(grantee)) END AS name
                                FROM schema, app, aclexplode(nspacl)
                               WHERE privilege_type = 'CREATE' AND grantee <> nspowner
                                 AND CASE WHEN grantee IN (0, app.oid) THEN NOT owned
                                          ELSE pg_has_role(app.oid, grantee, 'USAGE') END),
                 statements AS (
                     SELECT 1 AS step, format('GRANT USAGE, CREATE ON SCHEMA %I TO %I', current_schema(), current_user) AS statement
                       FROM schema WHERE NOT owned AND EXISTS (SELECT FROM creators)
                     UNION ALL
                     SELECT 2, format('REVOKE CREATE ON SCHEMA %I FROM %s', current_schema(), string_agg(name, ', ' ORDER BY name))
                       FROM creators HAVING count(*) > 0
                     UNION ALL
                     SELECT 3, format('GRANT USAGE ON SCHEMA %I TO %I', current_schema(), rolname) FROM schema, app
                      WHERE NOT owned AND NOT has_schema_privilege(app.oid, schema.oid, 'USAGE')
                        AND NOT has_schema_privilege(schema.oid, 'USAGE WITH GRANT OPTION'))
            SELECT string_agg(statement || ';', ' ' ORDER BY step) FROM statements
            """;

    /**
     * The schema in which the application will look for the tables once V32 has given it the right to
     * use theirs, which is the only parameter: the first one of its search_path that it can use.
     * current_schema() does not show that yet, because it skips a schema without the right.
     */
    private static final String FUTURE_SCHEMA = """
            SELECT nspname
              FROM regexp_split_to_table(current_setting('search_path'), '\\s*,\\s*') WITH ORDINALITY AS path(entry, position)
              JOIN pg_namespace ON nspname = CASE WHEN entry IN ('"$user"', '$user') THEN current_user
                                                  WHEN entry LIKE '"%' THEN btrim(entry, '"')
                                                  ELSE lower(entry) END
             WHERE nspname = ? OR has_schema_privilege(pg_namespace.oid, 'USAGE')
             ORDER BY position LIMIT 1
            """;

    /** The only value, or null when there is no row or no value. */
    private static final ResultSetExtractor<String> TEXT = rs -> rs.next() ? rs.getString(1) : null;

    private final DataSource application;
    private final DataSource maintenance;
    private final boolean allowBypass;

    public DatabaseLockCheck(DataSource application, @Qualifier("maintenance") DataSource maintenance,
                             @Value("${faultlens.datasource.allow-lock-bypass:false}") boolean allowBypass) {
        this.application = application;
        this.maintenance = maintenance;
        this.allowBypass = allowBypass;
    }

    /** Throws when the application's own connections could bypass the lock, unless that is allowed. */
    public void requireRestrictedApplicationRole() {
        refuseBypass(BYPASS);
    }

    /**
     * After the migrations: throws when the policies are off, unless that is allowed, or when the
     * application does not find the tables at all.
     */
    public void requireLockInForce() {
        refuseBypass(UNPROTECTED);
        String schema = ownerQuery("SELECT current_schema()");
        String visible = applicationQuery("SELECT current_schema()");
        if (!schema.equals(visible)) {
            throw new IllegalStateException(("The database user '%s' of the application may not use the schema %s of the "
                    + "tables, or has another search_path. %s").formatted(applicationUser(), schema, HELP));
        }
    }

    /**
     * Throws when migrations, partitions and retention would run as the restricted role, because
     * DB_OWNER_USER is missing, or as any other user that cannot do it.
     */
    public void requireSchemaOwner() {
        String problem = ownerQuery(NOT_AN_OWNER);
        if (problem != null) {
            throw new IllegalStateException("The database user '%s' for migrations, partitions and retention %s. %s"
                    .formatted(ownerQuery("SELECT current_user"), problem, HELP));
        }
    }

    /**
     * Throws when V32 could not set up the rights of {@code role}, or when the application would not
     * find the tables afterwards. Both would be noticed later as well, but only after V28 to V31 have
     * made a return to the old version impossible.
     */
    public void requirePreparedSchema(String role) {
        if (ownerQuery("SELECT rolname FROM pg_roles WHERE rolname = ?", role) == null) {
            throw new IllegalStateException("The database role " + role + " is missing. " + HELP);
        }
        String statements = ownerQuery(SCHEMA_STATEMENTS, role);
        if (statements != null) {
            throw new IllegalStateException(("The migrations cannot set the rights of %s on the schema, which belongs to "
                    + "another user. Run once as a superuser: %s See deploy/APP_ROLE.md").formatted(role, statements));
        }
        requireSameSchema();
    }

    private void requireSameSchema() {
        String schema = ownerQuery("SELECT current_schema()");
        if (!schema.equals(applicationQuery(FUTURE_SCHEMA, schema))) {
            String user = applicationUser();
            throw new IllegalStateException(("The database user '%s' of the application would not find the tables in the "
                    + "schema %s. Run once: %s; See deploy/APP_ROLE.md").formatted(user, schema, ownerQuery(
                            "SELECT format('ALTER ROLE %I IN DATABASE %I SET search_path = %I', ?, current_database(), ?)",
                            user, schema)));
        }
    }

    private void refuseBypass(String finding) {
        String user = applicationUser();
        String problem = ownerQuery(finding, user);
        if (problem == null) {
            return;
        }
        String message = ("The database user '%s' of the application %s, itself or through a role it is a member of: "
                + "the database would not separate the projects.").formatted(user, problem);
        if (!allowBypass) {
            throw new IllegalStateException(message + " " + HELP);
        }
        log.warn("{} Accepted because of DB_ALLOW_LOCK_BYPASS=true. {}", message, HELP);
    }

    private String applicationUser() {
        return applicationQuery("SELECT session_user");
    }

    private String applicationQuery(String sql, Object... arguments) {
        return query(application, "DB_USER", sql, arguments);
    }

    private String ownerQuery(String sql, Object... arguments) {
        return query(maintenance, "DB_OWNER_USER", sql, arguments);
    }

    private static String query(DataSource dataSource, String variable, String sql, Object... arguments) {
        try {
            return new JdbcTemplate(dataSource).query(sql, TEXT, arguments);
        } catch (DataAccessException ex) {
            throw new IllegalStateException("Could not check the database user (" + variable
                    + "). Is the database up, does the role exist, is the password right? " + HELP, ex);
        }
    }
}
