package db.migration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.atomic.AtomicInteger;
import org.flywaydb.core.api.migration.Context;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

class V33LogEntriesProjectSearchIndexTest {

    @Test
    void verifyParentIndexReadyRejectsInvalidOrIncompleteAttachment() throws Exception {
        Statement statement = mock(Statement.class);

        ResultSet invalidParent = readinessRow(false, 4, 4);
        when(statement.executeQuery(anyString())).thenReturn(invalidParent);
        assertThatThrownBy(() -> V33__log_entries_project_search_index.verifyParentIndexReady(
                statement, V33__log_entries_project_search_index.MESSAGE_PARENT))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(V33__log_entries_project_search_index.MESSAGE_PARENT)
                .hasMessageContaining("indisvalid=false");

        ResultSet missingPartition = readinessRow(true, 4, 3);
        when(statement.executeQuery(anyString())).thenReturn(missingPartition);
        assertThatThrownBy(() -> V33__log_entries_project_search_index.verifyParentIndexReady(
                statement, V33__log_entries_project_search_index.RAW_LINE_PARENT))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(V33__log_entries_project_search_index.RAW_LINE_PARENT)
                .hasMessageContaining("3/4");

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(statement, times(2)).executeQuery(sqlCaptor.capture());
        assertThat(sqlCaptor.getAllValues()).allSatisfy(sql -> assertThat(sql)
                .contains("relnamespace")
                .contains("'log_entries'::regclass"));
    }

    @Test
    void migrateLeavesOldIndexesInPlaceWhenVerificationFails() throws Exception {
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        when(connection.createStatement()).thenReturn(statement);
        Context context = mock(Context.class);
        when(context.getConnection()).thenReturn(connection);

        ResultSet emptyPartitions = mock(ResultSet.class);
        when(emptyPartitions.next()).thenReturn(false);
        ResultSet invalid = readinessRow(false, 2, 1);

        when(statement.executeQuery(anyString())).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            if (sql.contains("valid_attached")) {
                return invalid;
            }
            return emptyPartitions;
        });

        V33__log_entries_project_search_index migration =
                new V33__log_entries_project_search_index(3, 0L, millis -> {});

        assertThatThrownBy(() -> migration.migrate(context))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Refusing to drop old trigram indexes");

        verify(statement, never()).execute("DROP INDEX IF EXISTS "
                + V33__log_entries_project_search_index.OLD_MESSAGE_PARENT);
        verify(statement, never()).execute("DROP INDEX IF EXISTS "
                + V33__log_entries_project_search_index.OLD_RAW_LINE_PARENT);
    }

    @Test
    void dropOldIndexSetsLockTimeoutRetriesOn55P03AndResetsSetting() throws Exception {
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        when(connection.createStatement()).thenReturn(statement);

        SQLException lockTimeout = new SQLException("canceling statement due to lock timeout", "55P03");
        AtomicInteger dropCalls = new AtomicInteger();
        when(statement.execute("DROP INDEX IF EXISTS " + V33__log_entries_project_search_index.OLD_MESSAGE_PARENT))
                .thenAnswer(invocation -> {
                    if (dropCalls.incrementAndGet() < 3) {
                        throw lockTimeout;
                    }
                    return false;
                });

        AtomicInteger sleeps = new AtomicInteger();
        V33__log_entries_project_search_index migration =
                new V33__log_entries_project_search_index(5, 10L, millis -> sleeps.incrementAndGet());

        migration.dropOldIndex(connection, V33__log_entries_project_search_index.OLD_MESSAGE_PARENT);

        assertThat(dropCalls.get()).isEqualTo(3);
        assertThat(sleeps.get()).isEqualTo(2);
        InOrder order = inOrder(statement);
        order.verify(statement).execute("SET lock_timeout = '5s'");
        order.verify(statement, times(3))
                .execute("DROP INDEX IF EXISTS " + V33__log_entries_project_search_index.OLD_MESSAGE_PARENT);
        order.verify(statement).execute("RESET lock_timeout");
    }

    @Test
    void dropOldIndexFailsClearlyAfterMaxRetriesAndStillResetsLockTimeout() throws Exception {
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        when(connection.createStatement()).thenReturn(statement);

        SQLException lockTimeout = new SQLException("canceling statement due to lock timeout", "55P03");
        doThrow(lockTimeout).when(statement)
                .execute("DROP INDEX IF EXISTS " + V33__log_entries_project_search_index.OLD_RAW_LINE_PARENT);

        V33__log_entries_project_search_index migration =
                new V33__log_entries_project_search_index(3, 0L, millis -> {});

        assertThatThrownBy(() -> migration.dropOldIndex(
                connection, V33__log_entries_project_search_index.OLD_RAW_LINE_PARENT))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining(V33__log_entries_project_search_index.OLD_RAW_LINE_PARENT)
                .hasMessageContaining("after 3 attempts")
                .hasMessageContaining("lock_timeout=5s")
                .hasMessageContaining("non-transactional")
                .hasMessageContaining("flyway repair")
                .hasMessageContaining("DELETE FROM flyway_schema_history WHERE NOT success;")
                .hasMessageContaining("kept")
                .hasCause(lockTimeout);

        verify(statement, times(3))
                .execute("DROP INDEX IF EXISTS " + V33__log_entries_project_search_index.OLD_RAW_LINE_PARENT);
        verify(statement).execute("RESET lock_timeout");
    }

    @Test
    void dropOldIndexDoesNotRetryOtherSqlErrorsAndResetsLockTimeout() throws Exception {
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        when(connection.createStatement()).thenReturn(statement);

        SQLException permissionDenied = new SQLException("must be owner of index", "42501");
        doThrow(permissionDenied).when(statement)
                .execute("DROP INDEX IF EXISTS " + V33__log_entries_project_search_index.OLD_MESSAGE_PARENT);

        V33__log_entries_project_search_index migration =
                new V33__log_entries_project_search_index(5, 0L, millis -> {});

        assertThatThrownBy(() -> migration.dropOldIndex(
                connection, V33__log_entries_project_search_index.OLD_MESSAGE_PARENT))
                .isSameAs(permissionDenied);

        verify(statement, times(1))
                .execute("DROP INDEX IF EXISTS " + V33__log_entries_project_search_index.OLD_MESSAGE_PARENT);
        verify(statement).execute("RESET lock_timeout");
    }

    private static ResultSet readinessRow(boolean valid, int totalPartitions, int validAttached) throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.next()).thenReturn(true);
        when(rs.getBoolean(1)).thenReturn(valid);
        when(rs.getInt(2)).thenReturn(totalPartitions);
        when(rs.getInt(3)).thenReturn(validAttached);
        return rs;
    }
}
