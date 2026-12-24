package db.migration;

import java.sql.Connection;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * P10 / 2.3: index for the log context view ({@code GET /logs/{id}/context}): the entries just
 * before and after one entry of the same source and pod, ordered by (timestamp, id).
 *
 * <p>Built without blocking ingest. {@code CREATE INDEX CONCURRENTLY} is not supported on a
 * partitioned table, so (as the PostgreSQL docs describe): the parent index is created
 * {@code ON ONLY} log_entries (invalid, metadata only), each partition's index is built
 * {@code CONCURRENTLY} and attached; the parent becomes valid when every partition is attached.
 * Partitions created meanwhile (LogPartitionMaintenance) get the index from the parent. Not in a
 * transaction (CONCURRENTLY cannot run in one), and re-runnable: an invalid leftover of an
 * interrupted build is dropped and rebuilt.
 *
 * <p>Rollback: {@code DROP INDEX idx_log_entries_context;} (drops the partitions' indexes too).
 */
public class V26__log_entries_context_index extends BaseJavaMigration {
    static final String PARENT = "idx_log_entries_context";
    static final String COLUMNS = "(source_id, pod_name, timestamp, id)";

    @Override
    public boolean canExecuteInTransaction() {
        return false;
    }

    @Override
    public void migrate(Context context) throws Exception {
        LogEntriesPartitionIndex.build(context.getConnection(), PARENT, COLUMNS, V26__log_entries_context_index::indexName);
    }

    /** log_entries_20261109 -> log_entries_20261109_context_idx (within the 63-byte limit). */
    static String indexName(String partition) {
        return partition + "_context_idx";
    }

}
