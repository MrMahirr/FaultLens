package db.migration;

import java.sql.Connection;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/** P11 / 3: project-local log entry timeline, built concurrently across daily partitions. */
public class V29__log_entries_project_index extends BaseJavaMigration {
    static final String PARENT = "idx_log_entries_project";
    static final String COLUMNS = "(project_id, timestamp DESC, id DESC)";

    @Override
    public boolean canExecuteInTransaction() {
        return false;
    }

    @Override
    public void migrate(Context context) throws Exception {
        Connection connection = context.getConnection();
        LogEntriesPartitionIndex.build(connection, PARENT, COLUMNS, V29__log_entries_project_index::indexName);
    }

    /** Suffix keeps the partition index under PostgreSQL's 63-byte identifier limit. */
    static String indexName(String partition) {
        return partition + "_project_idx";
    }
}
