package db.migration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

class LogEntriesPartitionIndexTest {
    @Test
    void definitionOmitsUsingClauseForDefaultBtree() {
        assertThat(LogEntriesPartitionIndex.definition(null, "(project_id, timestamp DESC)"))
                .isEqualTo("(project_id, timestamp DESC)");
        assertThat(LogEntriesPartitionIndex.definition("   ", "(project_id, timestamp DESC)"))
                .isEqualTo("(project_id, timestamp DESC)");
    }

    @Test
    void definitionPrependsUsingClauseWhenAccessMethodGiven() {
        assertThat(LogEntriesPartitionIndex.definition("gin", "(project_id, lower(message) gin_trgm_ops)"))
                .isEqualTo("USING gin (project_id, lower(message) gin_trgm_ops)");
    }

    @Test
    void buildWithAccessMethodCreatesGinIndexesAndRebuildsInvalidChild() throws Exception {
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        when(connection.createStatement()).thenReturn(statement);

        ResultSet partitions = mock(ResultSet.class);
        when(partitions.next()).thenReturn(true, true, false);
        when(partitions.getString(1)).thenReturn("log_entries_20261215", "log_entries_default");

        ResultSet exists = singleBoolean(true);
        ResultSet notAttached = emptyResult();
        ResultSet missingValidity = emptyResult();
        ResultSet invalidValidity = singleBoolean(false);

        when(statement.executeQuery(anyString())).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            if (sql.contains("inhparent = 'log_entries'::regclass")) {
                return partitions;
            }
            if (sql.startsWith("SELECT to_regclass(")) {
                return exists;
            }
            if (sql.contains("child_definition.indisvalid")) {
                return notAttached;
            }
            if (sql.contains("SELECT x.indisvalid")) {
                return sql.contains("log_entries_default") ? invalidValidity : missingValidity;
            }
            if (sql.contains("AND i.inhparent =")) {
                return notAttached;
            }
            throw new AssertionError("Unexpected query: " + sql);
        });

        String parent = V33__log_entries_project_search_index.MESSAGE_PARENT;
        String columns = V33__log_entries_project_search_index.MESSAGE_COLUMNS;
        LogEntriesPartitionIndex.build(connection, parent, "gin", columns,
                V33__log_entries_project_search_index::messageIndexName);

        InOrder order = inOrder(statement);
        order.verify(statement).execute("CREATE INDEX IF NOT EXISTS " + parent
                + " ON ONLY log_entries USING gin " + columns);
        order.verify(statement).execute("CREATE INDEX CONCURRENTLY IF NOT EXISTS "
                + "log_entries_20261215_project_message_trgm_idx ON log_entries_20261215 USING gin " + columns);
        order.verify(statement).execute("ALTER INDEX " + parent
                + " ATTACH PARTITION log_entries_20261215_project_message_trgm_idx");
        order.verify(statement).execute("DROP INDEX CONCURRENTLY IF EXISTS "
                + "log_entries_default_project_message_trgm_idx");
        order.verify(statement).execute("CREATE INDEX CONCURRENTLY IF NOT EXISTS "
                + "log_entries_default_project_message_trgm_idx ON log_entries_default USING gin " + columns);
        order.verify(statement).execute("ALTER INDEX " + parent
                + " ATTACH PARTITION log_entries_default_project_message_trgm_idx");
        order.verify(statement).execute("ANALYZE log_entries");
    }

    @Test
    void buildWithoutMethodKeepsBtreeSqlForExistingMigrations() throws Exception {
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        when(connection.createStatement()).thenReturn(statement);

        ResultSet partitions = mock(ResultSet.class);
        when(partitions.next()).thenReturn(true, false);
        when(partitions.getString(1)).thenReturn("log_entries_20261215");

        ResultSet exists = singleBoolean(true);
        ResultSet empty = emptyResult();

        when(statement.executeQuery(anyString())).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            if (sql.contains("inhparent = 'log_entries'::regclass")) {
                return partitions;
            }
            if (sql.startsWith("SELECT to_regclass(")) {
                return exists;
            }
            return empty;
        });

        LogEntriesPartitionIndex.build(connection, V29__log_entries_project_index.PARENT,
                V29__log_entries_project_index.COLUMNS, V29__log_entries_project_index::indexName);

        InOrder order = inOrder(statement);
        order.verify(statement).execute("CREATE INDEX IF NOT EXISTS idx_log_entries_project ON ONLY log_entries "
                + "(project_id, timestamp DESC, id DESC)");
        order.verify(statement).execute("CREATE INDEX CONCURRENTLY IF NOT EXISTS log_entries_20261215_project_idx "
                + "ON log_entries_20261215 (project_id, timestamp DESC, id DESC)");
        order.verify(statement).execute("ALTER INDEX idx_log_entries_project "
                + "ATTACH PARTITION log_entries_20261215_project_idx");
        order.verify(statement).execute("ANALYZE log_entries");
    }

    @Test
    void v33MetadataAndPartitionIndexNamesStayWithinPostgresLimits() {
        V33__log_entries_project_search_index migration = new V33__log_entries_project_search_index();
        assertThat(migration.canExecuteInTransaction()).isFalse();

        for (String partition : new String[] {"log_entries_20261215", "log_entries_default"}) {
            assertThat(V33__log_entries_project_search_index.messageIndexName(partition)
                    .getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(63);
            assertThat(V33__log_entries_project_search_index.rawLineIndexName(partition)
                    .getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(63);
        }
    }

    private static ResultSet singleBoolean(boolean value) throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.next()).thenReturn(true);
        when(rs.getBoolean(1)).thenReturn(value);
        return rs;
    }

    private static ResultSet emptyResult() throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.next()).thenReturn(false);
        return rs;
    }
}
