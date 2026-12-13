package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.flywaydb.core.api.migration.Context;
import org.junit.jupiter.api.Test;

class TenantColumnsIT extends AbstractIntegrationTest {
    private static final List<String> TABLES = List.of("log_sources", "log_entries", "log_groups",
            "log_group_comments", "log_group_events", "analyses", "alarms", "alarm_rules", "api_keys", "deployments");

    @Test
    void existingRowsMoveToTheDefaultProject() throws Exception {
        String database = WorkspaceMigrationIT.createDatabase();
        try {
            WorkspaceMigrationIT.migrate(database, "27");
            try (Connection connection = WorkspaceMigrationIT.connection(database); Statement s = connection.createStatement()) {
                s.execute("INSERT INTO log_sources(name,type) VALUES ('src','test')");
                LocalDate day = LocalDate.now(ZoneOffset.UTC);
                String datedPartition = ensurePartition(s, day);
                s.execute("INSERT INTO log_entries(severity,message,timestamp) VALUES ('INFO','dated','" + day
                        + " 12:00:00+00'),('INFO','default','2001-01-01')");
                var datedRow = s.executeQuery("SELECT tableoid::regclass::text FROM log_entries WHERE message='dated'");
                assertThat(datedRow.next()).isTrue();
                assertThat(datedRow.getString(1)).isEqualTo(datedPartition);
                var defaultRow = s.executeQuery("SELECT tableoid::regclass::text FROM log_entries WHERE message='default'");
                assertThat(defaultRow.next()).isTrue();
                assertThat(defaultRow.getString(1)).isEqualTo("log_entries_default");
                s.execute("INSERT INTO log_groups(fingerprint,severity) VALUES ('tenant-it','INFO')");
                s.execute("INSERT INTO log_group_comments(group_id,author,body) SELECT id,'it','comment' FROM log_groups WHERE fingerprint='tenant-it'");
                s.execute("INSERT INTO log_group_events(group_id,type) SELECT id,'CREATED' FROM log_groups WHERE fingerprint='tenant-it'");
                s.execute("INSERT INTO analyses(root_cause) VALUES ('cause')");
                s.execute("INSERT INTO alarms(rule_name,severity,status,triggered_at) VALUES ('rule','INFO','OPEN',now())");
                s.execute("INSERT INTO alarm_rules(name,type,severity,pattern) VALUES ('rule','PATTERN','INFO','test')");
                s.execute("INSERT INTO api_keys(name,prefix,secret_hash,scopes) VALUES ('key','prefix','hash','')");
                s.execute("INSERT INTO deployments(service_name,deployed_at) VALUES ('svc',now())");
            }
            Map<String, Long> counts = new HashMap<>();
            try (Connection connection = WorkspaceMigrationIT.connection(database); Statement s = connection.createStatement()) {
                for (String table : TABLES) {
                    var rs = s.executeQuery("SELECT count(*) FROM " + table);
                    rs.next();
                    counts.put(table, rs.getLong(1));
                }
            }
            WorkspaceMigrationIT.migrate(database, "30");
            try (Connection connection = WorkspaceMigrationIT.connection(database); Statement s = connection.createStatement()) {
                for (String table : TABLES) {
                    var rs = s.executeQuery("SELECT count(*), count(*) FILTER (WHERE workspace_id=1 AND project_id=1) FROM " + table);
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getLong(1)).as(table + " row count").isEqualTo(counts.get(table));
                    assertThat(rs.getLong(2)).as(table).isEqualTo(rs.getLong(1));
                }
            }
        } finally {
            WorkspaceMigrationIT.dropDatabase(database);
        }
    }

    @Test
    void fingerprintUniquenessIsScopedToProjectAndForeignKeysAreValidated() throws Exception {
        String database = WorkspaceMigrationIT.createDatabase();
        try {
            WorkspaceMigrationIT.migrate(database, "30");
            try (Connection connection = WorkspaceMigrationIT.connection(database); Statement s = connection.createStatement()) {
                s.execute("INSERT INTO workspaces(slug,name,type) VALUES ('second-space','Second','PERSONAL')");
                s.execute("INSERT INTO projects(workspace_id,slug,name) VALUES (2,'second-project','Second')");
                s.execute("INSERT INTO log_groups(fingerprint,severity) VALUES ('same-fp','INFO')");
                s.execute("INSERT INTO log_groups(fingerprint,severity,project_id,workspace_id) VALUES ('same-fp','INFO',2,2)");
                assertThatThrownBy(() -> s.execute("INSERT INTO log_groups(fingerprint,severity) VALUES ('same-fp','INFO')"))
                        .isInstanceOf(SQLException.class);
                assertThatThrownBy(() -> s.execute("INSERT INTO log_sources(name,type,project_id,workspace_id) VALUES ('bad','test',2,1)"))
                        .isInstanceOf(SQLException.class);
                var fk = s.executeQuery("SELECT count(*) FROM pg_constraint WHERE conname LIKE '%_project_workspace_fk' AND convalidated");
                fk.next();
                assertThat(fk.getInt(1)).isEqualTo(9);
                var parent = s.executeQuery("SELECT i.indisvalid FROM pg_index i WHERE i.indexrelid='idx_log_entries_project'::regclass");
                assertThat(parent.next()).isTrue();
                assertThat(parent.getBoolean(1)).isTrue();
            }
        } finally {
            WorkspaceMigrationIT.dropDatabase(database);
        }
    }

    @Test
    void projectIndexMigrationRebuildsAnInvalidPartitionIndex() throws Exception {
        String database = WorkspaceMigrationIT.createDatabase();
        try {
            WorkspaceMigrationIT.migrate(database, "28");
            try (Connection connection = WorkspaceMigrationIT.connection(database); Statement s = connection.createStatement()) {
                String datedPartition = ensurePartition(s, LocalDate.now(ZoneOffset.UTC));
                s.execute("CREATE INDEX idx_log_entries_project ON ONLY log_entries (project_id, timestamp DESC, id DESC)");
                s.execute("CREATE INDEX ON " + datedPartition + " (project_id, timestamp DESC, id DESC)");
                var attachedName = s.executeQuery("SELECT child_index.relname FROM pg_index child_definition "
                        + "JOIN pg_class child_index ON child_index.oid=child_definition.indexrelid "
                        + "JOIN pg_class child_table ON child_table.oid=child_definition.indrelid "
                        + "WHERE child_table.relname='" + datedPartition + "' AND child_definition.indisvalid "
                        + "AND pg_get_indexdef(child_definition.indexrelid) LIKE '%project_id%' "
                        + "AND pg_get_indexdef(child_definition.indexrelid) LIKE '%id DESC%' "
                        + "ORDER BY child_index.relname LIMIT 1");
                assertThat(attachedName.next()).isTrue();
                s.execute("ALTER INDEX idx_log_entries_project ATTACH PARTITION " + attachedName.getString(1));
                s.execute("INSERT INTO log_entries(severity,message,timestamp) VALUES ('INFO','one','2001-01-01'),('INFO','two','2001-01-02')");
                assertThatThrownBy(() -> s.execute("CREATE UNIQUE INDEX CONCURRENTLY log_entries_default_project_idx "
                        + "ON log_entries_default(project_id)"))
                        .isInstanceOf(SQLException.class);
                var invalid = s.executeQuery("SELECT indisvalid FROM pg_index WHERE indexrelid='log_entries_default_project_idx'::regclass");
                assertThat(invalid.next()).isTrue();
                assertThat(invalid.getBoolean(1)).isFalse();
            }
            try (Connection connection = WorkspaceMigrationIT.connection(database); Statement s = connection.createStatement()) {
                Context context = mock(Context.class);
                when(context.getConnection()).thenReturn(connection);
                new db.migration.V29__log_entries_project_index().migrate(context);
                var attachedCounts = s.executeQuery("""
                        SELECT (SELECT count(*) FROM pg_inherits partition_link
                                 WHERE partition_link.inhparent='log_entries'::regclass),
                               (SELECT count(*) FROM pg_inherits index_link
                                 JOIN pg_index child_definition ON child_definition.indexrelid=index_link.inhrelid
                                WHERE index_link.inhparent='idx_log_entries_project'::regclass
                                  AND child_definition.indisvalid),
                               (SELECT count(*) FROM (
                                  SELECT child_definition.indrelid
                                    FROM pg_inherits index_link
                                    JOIN pg_index child_definition ON child_definition.indexrelid=index_link.inhrelid
                                   WHERE index_link.inhparent='idx_log_entries_project'::regclass
                                   GROUP BY child_definition.indrelid HAVING count(*) > 1) duplicates)
                        """);
                assertThat(attachedCounts.next()).isTrue();
                assertThat(attachedCounts.getInt(1)).isEqualTo(attachedCounts.getInt(2));
                assertThat(attachedCounts.getInt(3)).isZero();
                var parent = s.executeQuery("SELECT indisvalid FROM pg_index WHERE indexrelid='idx_log_entries_project'::regclass");
                assertThat(parent.next()).isTrue();
                assertThat(parent.getBoolean(1)).isTrue();
            }
        } finally {
            WorkspaceMigrationIT.dropDatabase(database);
        }
    }

    /**
     * Partitions are UTC days, while CURRENT_DATE follows the session time zone (the JVM's), so the
     * day is passed explicitly instead of relying on the partitions V19 creates.
     */
    private static String ensurePartition(Statement statement, LocalDate day) throws SQLException {
        statement.execute("SELECT faultlens_ensure_log_partitions('" + day + "', '" + day + "')");
        return "log_entries_" + day.format(DateTimeFormatter.BASIC_ISO_DATE);
    }
}
