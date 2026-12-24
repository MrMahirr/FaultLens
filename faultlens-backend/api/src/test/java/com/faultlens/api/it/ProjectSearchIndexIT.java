package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.Date;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/** P11 / 8: project-scoped trigram GIN indexes on log_entries (V33) replace the global V18/V19 ones. */
class ProjectSearchIndexIT extends AbstractIntegrationTest {
    private static final List<String> NEW_PARENTS = List.of(
            "idx_log_entries_project_message_trgm",
            "idx_log_entries_project_raw_line_trgm");
    private static final List<String> OLD_PARENTS = List.of(
            "idx_log_entries_message_trgm",
            "idx_log_entries_raw_line_trgm");

    private final JdbcTemplate owner = ownerJdbc();

    @Test
    void projectScopedTrigramIndexesExistOnParentAndEveryPartition() {
        assertThat(indexDef("idx_log_entries_project_message_trgm"))
                .contains("USING gin (project_id, lower(message) gin_trgm_ops)");
        assertThat(indexDef("idx_log_entries_project_raw_line_trgm"))
                .contains("USING gin (project_id, lower(raw_line) gin_trgm_ops)");

        // Read partitions, parent validity and attached child indexes in a single snapshot so
        // concurrent partition maintenance cannot cause a false mismatch between two queries.
        List<Map<String, Object>> coverage = owner.queryForList("""
                SELECT parent_cls.relname AS parent_name,
                       parent_idx.indisvalid AS parent_valid,
                       part_cls.relname AS partition_name,
                       EXISTS (
                           SELECT 1
                             FROM pg_inherits idx_inh
                             JOIN pg_index child_idx ON child_idx.indexrelid = idx_inh.inhrelid
                            WHERE idx_inh.inhparent = parent_cls.oid
                              AND child_idx.indrelid = part.inhrelid
                              AND child_idx.indisvalid
                       ) AS has_valid_index
                  FROM pg_inherits part
                  JOIN pg_class part_cls ON part_cls.oid = part.inhrelid
                  JOIN pg_class parent_cls ON parent_cls.relname IN (?, ?)
                  JOIN pg_index parent_idx ON parent_idx.indexrelid = parent_cls.oid
                 WHERE part.inhparent = 'log_entries'::regclass
                 ORDER BY parent_cls.relname, part_cls.relname
                """, NEW_PARENTS.get(0), NEW_PARENTS.get(1));

        Set<String> partitions = coverage.stream()
                .map(row -> (String) row.get("partition_name"))
                .collect(Collectors.toSet());
        assertThat(partitions).contains("log_entries_default").hasSizeGreaterThan(1);

        Set<String> parents = coverage.stream()
                .map(row -> (String) row.get("parent_name"))
                .collect(Collectors.toSet());
        assertThat(parents).containsExactlyInAnyOrderElementsOf(NEW_PARENTS);

        assertThat(coverage).allSatisfy(row -> {
            assertThat((Boolean) row.get("parent_valid"))
                    .as("%s valid", row.get("parent_name")).isTrue();
            assertThat((Boolean) row.get("has_valid_index"))
                    .as("%s attached on %s", row.get("parent_name"), row.get("partition_name")).isTrue();
        });

        for (String old : OLD_PARENTS) {
            assertThat(owner.queryForObject("SELECT to_regclass(?)", String.class, old))
                    .as("%s dropped", old).isNull();
        }
        assertThat(owner.queryForObject("""
                SELECT count(*)
                  FROM pg_inherits p
                  JOIN pg_index x ON x.indrelid = p.inhrelid
                  JOIN pg_class idx ON idx.oid = x.indexrelid
                  JOIN pg_am am ON am.oid = idx.relam
                 WHERE p.inhparent = 'log_entries'::regclass
                   AND am.amname = 'gin'
                   AND pg_get_indexdef(x.indexrelid) NOT LIKE '%(project_id,%'
                """, Integer.class)).as("no unscoped GIN indexes on partitions").isZero();
        assertThat(owner.queryForObject(
                "SELECT has_schema_privilege(?, 'public', 'CREATE')", Boolean.class, APP_ROLE))
                .as("restricted role still has no CREATE privilege").isFalse();
    }

    @Test
    void newPartitionCreatedAfterMigrationGetsBothProjectSearchIndexes() {
        LocalDate future = LocalDate.of(2099, 6, 15);
        String partition = "log_entries_20990615";
        owner.queryForObject("SELECT faultlens_ensure_log_partitions(?, ?)", Integer.class,
                Date.valueOf(future), Date.valueOf(future));
        try {
            for (String parent : NEW_PARENTS) {
                assertThat(owner.queryForObject("""
                        SELECT count(*)
                          FROM pg_inherits inheritance
                          JOIN pg_index child_index ON child_index.indexrelid = inheritance.inhrelid
                          JOIN pg_class child_table ON child_table.oid = child_index.indrelid
                         WHERE inheritance.inhparent = ?::regclass
                           AND child_table.relname = ?
                           AND child_index.indisvalid
                        """, Integer.class, parent, partition))
                        .as("%s attached on %s", parent, partition).isEqualTo(1);
            }
            assertThat(owner.queryForObject("""
                    SELECT count(*)
                      FROM pg_index x
                      JOIN pg_class idx ON idx.oid = x.indexrelid
                      JOIN pg_am am ON am.oid = idx.relam
                     WHERE x.indrelid = ?::regclass AND am.amname = 'gin'
                    """, Integer.class, partition))
                    .as("only the two project-scoped GIN indexes on %s", partition).isEqualTo(2);
        } finally {
            owner.execute("DROP TABLE IF EXISTS " + partition);
        }
    }

    @Test
    void migrationFromV32RebuildsInvalidChildIndexAndDropsOldTrigramIndexes() throws Exception {
        String database = WorkspaceMigrationIT.createDatabase();
        try {
            WorkspaceMigrationIT.migrate(database, "32");
            try (Connection connection = WorkspaceMigrationIT.connection(database); Statement s = connection.createStatement()) {
                for (String old : OLD_PARENTS) {
                    var exists = s.executeQuery("SELECT to_regclass('" + old + "') IS NOT NULL");
                    assertThat(exists.next()).isTrue();
                    assertThat(exists.getBoolean(1)).as("%s exists at V32", old).isTrue();
                }
                // Simulate an interrupted V33 run leaving an invalid child index on log_entries_default.
                s.execute("INSERT INTO log_entries (workspace_id, project_id, severity, message, timestamp) VALUES "
                        + "(1, 1, 'INFO', 'one', '2001-01-01'), (1, 1, 'INFO', 'two', '2001-01-02')");
                assertThatThrownBy(() -> s.execute("CREATE UNIQUE INDEX CONCURRENTLY "
                        + "log_entries_default_project_message_trgm_idx ON log_entries_default(project_id)"))
                        .isInstanceOf(SQLException.class);
                var invalid = s.executeQuery("SELECT indisvalid FROM pg_index "
                        + "WHERE indexrelid = 'log_entries_default_project_message_trgm_idx'::regclass");
                assertThat(invalid.next()).isTrue();
                assertThat(invalid.getBoolean(1)).isFalse();
            }

            WorkspaceMigrationIT.migrate(database, "33");

            try (Connection connection = WorkspaceMigrationIT.connection(database); Statement s = connection.createStatement()) {
                for (String parent : NEW_PARENTS) {
                    var counts = s.executeQuery("""
                            SELECT (SELECT count(*) FROM pg_inherits WHERE inhparent = 'log_entries'::regclass),
                                   (SELECT count(*) FROM pg_inherits i
                                      JOIN pg_index x ON x.indexrelid = i.inhrelid
                                     WHERE i.inhparent = '%s'::regclass AND x.indisvalid),
                                   (SELECT indisvalid FROM pg_index WHERE indexrelid = '%s'::regclass)
                            """.formatted(parent, parent));
                    assertThat(counts.next()).isTrue();
                    assertThat(counts.getInt(2)).as("%s attached partitions", parent).isEqualTo(counts.getInt(1));
                    assertThat(counts.getBoolean(3)).as("%s valid", parent).isTrue();
                }
                for (String old : OLD_PARENTS) {
                    var gone = s.executeQuery("SELECT to_regclass('" + old + "') IS NULL");
                    assertThat(gone.next()).isTrue();
                    assertThat(gone.getBoolean(1)).as("%s dropped by V33", old).isTrue();
                }
            }
        } finally {
            WorkspaceMigrationIT.dropDatabase(database);
        }
    }

    private String indexDef(String index) {
        return owner.queryForObject("SELECT pg_get_indexdef(?::regclass)", String.class, index);
    }
}
