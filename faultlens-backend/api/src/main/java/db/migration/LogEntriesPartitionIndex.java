package db.migration;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * Shared concurrent parent/partition index builder for the partitioned log_entries table.
 *
 * <p>PostgreSQL cannot build a partitioned index concurrently. The parent is therefore declared
 * {@code ON ONLY} first, then each child index is built concurrently and attached; the parent
 * becomes valid once every partition has a valid attached index. A partition created while this
 * runs may already have an auto-named index attached by PostgreSQL, so attached valid indexes must
 * be detected independently of the chosen child index name.
 */
final class LogEntriesPartitionIndex {
    private LogEntriesPartitionIndex() {
    }

    static void build(Connection connection, String parent, String columns, Function<String, String> indexName)
            throws Exception {
        build(connection, parent, null, columns, indexName);
    }

    static void build(Connection connection, String parent, String method, String columns,
                      Function<String, String> indexName) throws Exception {
        String definition = definition(method, columns);
        try (Statement statement = connection.createStatement()) {
            statement.execute("CREATE INDEX IF NOT EXISTS " + parent + " ON ONLY log_entries " + definition);
            for (String partition : partitions(statement)) {
                try {
                    if (!partitionExists(statement, partition) || hasValidAttachedIndex(statement, partition, parent)) {
                        continue;
                    }
                    String index = indexName.apply(partition);
                    Boolean valid = validity(statement, index);
                    if (Boolean.FALSE.equals(valid)) {
                        statement.execute("DROP INDEX CONCURRENTLY IF EXISTS " + index);
                    }
                    if (!Boolean.TRUE.equals(valid)) {
                        statement.execute("CREATE INDEX CONCURRENTLY IF NOT EXISTS " + index + " ON " + partition + " " + definition);
                    }
                    if (!attached(statement, index, parent)) {
                        statement.execute("ALTER INDEX " + parent + " ATTACH PARTITION " + index);
                    }
                } catch (SQLException exception) {
                    // Retention may drop this partition between the catalog check and DDL.
                    if (!isMissingRelation(exception) || partitionExists(statement, partition)) {
                        throw exception;
                    }
                }
            }
            statement.execute("ANALYZE log_entries");
        }
    }

    static String definition(String method, String columns) {
        return method == null || method.isBlank() ? columns : "USING " + method + " " + columns;
    }

    private static List<String> partitions(Statement statement) throws Exception {
        List<String> names = new ArrayList<>();
        try (ResultSet rs = statement.executeQuery("""
                SELECT c.relname FROM pg_inherits i JOIN pg_class c ON c.oid = i.inhrelid
                 WHERE i.inhparent = 'log_entries'::regclass ORDER BY c.relname
                """)) {
            while (rs.next()) {
                names.add(rs.getString(1));
            }
        }
        return names;
    }

    private static boolean partitionExists(Statement statement, String partition) throws Exception {
        try (ResultSet rs = statement.executeQuery("SELECT to_regclass('" + partition + "') IS NOT NULL")) {
            return rs.next() && rs.getBoolean(1);
        }
    }

    private static boolean hasValidAttachedIndex(Statement statement, String partition, String parent)
            throws Exception {
        try (ResultSet rs = statement.executeQuery("""
                SELECT 1
                  FROM pg_inherits inheritance
                  JOIN pg_class child_index ON child_index.oid = inheritance.inhrelid
                  JOIN pg_index child_definition ON child_definition.indexrelid = child_index.oid
                  JOIN pg_class partition_table ON partition_table.oid = child_definition.indrelid
                 WHERE inheritance.inhparent = '%s'::regclass
                   AND partition_table.relname = '%s'
                   AND child_definition.indisvalid
                """.formatted(parent, partition))) {
            return rs.next();
        }
    }

    private static boolean isMissingRelation(SQLException exception) {
        return "42P01".equals(exception.getSQLState()) || "42704".equals(exception.getSQLState());
    }

    private static Boolean validity(Statement statement, String index) throws Exception {
        try (ResultSet rs = statement.executeQuery("""
                SELECT x.indisvalid FROM pg_index x JOIN pg_class c ON c.oid = x.indexrelid
                 WHERE c.relname = '%s'
                """.formatted(index))) {
            return rs.next() ? rs.getBoolean(1) : null;
        }
    }

    private static boolean attached(Statement statement, String index, String parent) throws Exception {
        try (ResultSet rs = statement.executeQuery("""
                SELECT 1 FROM pg_inherits i JOIN pg_class c ON c.oid = i.inhrelid
                 WHERE c.relname = '%s' AND i.inhparent = '%s'::regclass
                """.formatted(index, parent))) {
            return rs.next();
        }
    }
}
