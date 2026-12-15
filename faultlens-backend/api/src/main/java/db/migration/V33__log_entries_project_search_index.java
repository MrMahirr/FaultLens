package db.migration;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * P11 / 8: project-scoped trigram GIN indexes for log substring search, built concurrently across
 * daily partitions.
 *
 * <p>The global V18/V19 trigram indexes collect matches of all projects before BitmapAnding with
 * the project index, so frequent-term search counts grow with tenant count. Putting
 * {@code project_id} into the GIN index (via {@code btree_gin}) scopes the trigram scan to one
 * project. Once both new indexes are valid and attached to every partition, the old global trigram
 * indexes are dropped (with a bounded {@code lock_timeout} and retries) so inserts no longer
 * maintain them.
 *
 * <p>Rollback: recreate {@code idx_log_entries_message_trgm} and
 * {@code idx_log_entries_raw_line_trgm} on {@code log_entries}, then drop
 * {@code idx_log_entries_project_message_trgm} and {@code idx_log_entries_project_raw_line_trgm}.
 */
public class V33__log_entries_project_search_index extends BaseJavaMigration {
    static final String METHOD = "gin";
    static final String MESSAGE_PARENT = "idx_log_entries_project_message_trgm";
    static final String MESSAGE_COLUMNS = "(project_id, lower(message) gin_trgm_ops)";
    static final String RAW_LINE_PARENT = "idx_log_entries_project_raw_line_trgm";
    static final String RAW_LINE_COLUMNS = "(project_id, lower(raw_line) gin_trgm_ops)";
    static final String OLD_MESSAGE_PARENT = "idx_log_entries_message_trgm";
    static final String OLD_RAW_LINE_PARENT = "idx_log_entries_raw_line_trgm";

    /** Same convention as LogPartitionMaintenance.LOCK_TIMEOUT. */
    static final String LOCK_TIMEOUT = "5s";
    static final int DROP_MAX_ATTEMPTS = 5;
    static final long DROP_BACKOFF_MS = 1_000L;
    /** PostgreSQL SQLState for lock_not_available (lock_timeout exceeded). */
    static final String LOCK_NOT_AVAILABLE = "55P03";

    @FunctionalInterface
    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    private final int maxDropAttempts;
    private final long dropBackoffMs;
    private final Sleeper sleeper;

    public V33__log_entries_project_search_index() {
        this(DROP_MAX_ATTEMPTS, DROP_BACKOFF_MS, Thread::sleep);
    }

    V33__log_entries_project_search_index(int maxDropAttempts, long dropBackoffMs, Sleeper sleeper) {
        this.maxDropAttempts = maxDropAttempts;
        this.dropBackoffMs = dropBackoffMs;
        this.sleeper = sleeper;
    }

    @Override
    public boolean canExecuteInTransaction() {
        return false;
    }

    @Override
    public void migrate(Context context) throws Exception {
        Connection connection = context.getConnection();
        try (Statement statement = connection.createStatement()) {
            statement.execute("CREATE EXTENSION IF NOT EXISTS btree_gin");
        }
        LogEntriesPartitionIndex.build(connection, MESSAGE_PARENT, METHOD, MESSAGE_COLUMNS,
                V33__log_entries_project_search_index::messageIndexName);
        LogEntriesPartitionIndex.build(connection, RAW_LINE_PARENT, METHOD, RAW_LINE_COLUMNS,
                V33__log_entries_project_search_index::rawLineIndexName);

        // Verify both replacement indexes are valid and attached to every partition before
        // removing the old global trigram indexes.
        try (Statement statement = connection.createStatement()) {
            verifyParentIndexReady(statement, MESSAGE_PARENT);
            verifyParentIndexReady(statement, RAW_LINE_PARENT);
        }

        // DROP INDEX CONCURRENTLY is not supported on partitioned indexes; dropping the parent
        // takes an ACCESS EXCLUSIVE lock on log_entries and all partitions, so bound the wait and
        // retry briefly instead of blocking traffic indefinitely.
        dropOldIndex(connection, OLD_MESSAGE_PARENT);
        dropOldIndex(connection, OLD_RAW_LINE_PARENT);
    }

    static void verifyParentIndexReady(Statement statement, String parent) throws SQLException {
        String sql = """
                SELECT x.indisvalid,
                       (SELECT count(*) FROM pg_inherits WHERE inhparent = 'log_entries'::regclass) AS total_partitions,
                       (SELECT count(*)
                          FROM pg_inherits i
                          JOIN pg_index cx ON cx.indexrelid = i.inhrelid
                         WHERE i.inhparent = c.oid
                           AND cx.indisvalid) AS valid_attached
                  FROM pg_class c
                  JOIN pg_index x ON x.indexrelid = c.oid
                  JOIN pg_class t ON t.oid = x.indrelid
                 WHERE c.relname = '%s'
                   AND c.relnamespace = t.relnamespace
                   AND t.oid = 'log_entries'::regclass
                """.formatted(parent);
        try (ResultSet rs = statement.executeQuery(sql)) {
            if (!rs.next()) {
                throw new IllegalStateException("Refusing to drop old trigram indexes: replacement index "
                        + parent + " does not exist");
            }
            boolean valid = rs.getBoolean(1);
            int totalPartitions = rs.getInt(2);
            int validAttached = rs.getInt(3);
            if (!valid || validAttached != totalPartitions) {
                throw new IllegalStateException("Refusing to drop old trigram indexes: replacement index "
                        + parent + " is not ready (indisvalid=" + valid
                        + ", valid attached partitions=" + validAttached + "/" + totalPartitions + ")");
            }
        }
    }

    void dropOldIndex(Connection connection, String oldIndex) throws Exception {
        try (Statement statement = connection.createStatement()) {
            statement.execute("SET lock_timeout = '" + LOCK_TIMEOUT + "'");
            Throwable primary = null;
            try {
                for (int attempt = 1; attempt <= maxDropAttempts; attempt++) {
                    try {
                        statement.execute("DROP INDEX IF EXISTS " + oldIndex);
                        return;
                    } catch (SQLException ex) {
                        if (!LOCK_NOT_AVAILABLE.equals(ex.getSQLState())) {
                            throw ex;
                        }
                        if (attempt == maxDropAttempts) {
                            throw new SQLException("Could not drop old index " + oldIndex + " after "
                                    + maxDropAttempts + " attempts (lock_timeout=" + LOCK_TIMEOUT
                                    + "): active queries or DDL on log_entries hold a conflicting lock. "
                                    + "Flyway marks this non-transactional migration failed; the new "
                                    + "project-scoped indexes are kept, so retrying is cheap, but run "
                                    + "`flyway repair` (or as the schema owner: "
                                    + "`DELETE FROM flyway_schema_history WHERE NOT success;`) "
                                    + "before retrying during a quieter window",
                                    ex.getSQLState(), ex);
                        }
                        try {
                            sleeper.sleep(dropBackoffMs);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException("Interrupted while waiting to retry DROP INDEX "
                                    + oldIndex, interrupted);
                        }
                    }
                }
            } catch (Throwable ex) {
                primary = ex;
                throw ex;
            } finally {
                try {
                    statement.execute("RESET lock_timeout");
                } catch (SQLException resetEx) {
                    if (primary != null) {
                        primary.addSuppressed(resetEx);
                    } else {
                        throw resetEx;
                    }
                }
            }
        }
    }

    /** Suffix keeps the partition index under PostgreSQL's 63-byte identifier limit. */
    static String messageIndexName(String partition) {
        return partition + "_project_message_trgm_idx";
    }

    /** Suffix keeps the partition index under PostgreSQL's 63-byte identifier limit. */
    static String rawLineIndexName(String partition) {
        return partition + "_project_raw_line_trgm_idx";
    }
}
