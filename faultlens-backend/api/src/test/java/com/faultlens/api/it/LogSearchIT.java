package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

/** P08 / P11: bounded log queries, slice-based text search and trigram-backed substring search. */
class LogSearchIT extends AbstractIntegrationTest {
    private final JdbcTemplate jdbc = ownerJdbc();

    private void insert(String message, Instant at) {
        jdbc.update("insert into log_entries (workspace_id, project_id, severity, message, raw_line, timestamp) "
                        + "values (1, 1, 'ERROR', ?, ?, ?)",
                message, at + " ERROR " + message, java.sql.Timestamp.from(at));
    }

    private JsonNode data(String query) {
        ResponseEntity<JsonNode> response = get("/api/v1/logs?" + query, adminToken());
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return response.getBody().at("/data");
    }

    @Test
    void withoutATimeRangeOnlyTheLastDayIsSearched() {
        String marker = "srch" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        insert("Payment " + marker + " declined", Instant.now().minus(1, ChronoUnit.HOURS));
        insert("Payment " + marker + " declined", Instant.now().minus(3, ChronoUnit.DAYS));

        JsonNode lastDay = data("search=" + marker.toUpperCase());
        assertThat(lastDay.at("/content").size()).isEqualTo(1); // case-insensitive, last 24 h
        assertThat(lastDay.at("/total_elements").isNull()).isTrue();
        assertThat(lastDay.at("/total_pages").isNull()).isTrue();
        assertThat(lastDay.at("/has_next").asBoolean()).isFalse();

        assertThat(data("search=" + marker + "&from=1970-01-01T00:00:00Z").at("/content").size())
                .isEqualTo(2); // explicit range
        assertThat(data("search=" + marker + "&to=" + Instant.now().minus(2, ChronoUnit.DAYS)).at("/content").size())
                .isEqualTo(1);
    }

    @Test
    void textSearchSkipsCountQueryAndReportsHasNextAtPageBoundary() {
        String marker = "slice" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        Instant now = Instant.now();
        insert("Event " + marker + " #1", now.minus(3, ChronoUnit.MINUTES));
        insert("Event " + marker + " #2", now.minus(2, ChronoUnit.MINUTES));
        insert("Event " + marker + " #3", now.minus(1, ChronoUnit.MINUTES));

        // Page 0 of size 2 -> 2 rows, has_next = true, totals null.
        JsonNode page0 = data("search=" + marker + "&size=2&page=0");
        assertThat(page0.at("/content").size()).isEqualTo(2);
        assertThat(page0.at("/has_next").asBoolean()).isTrue();
        assertThat(page0.at("/total_elements").isNull()).isTrue();
        assertThat(page0.at("/total_pages").isNull()).isTrue();

        // Page 1 of size 2 -> 1 row, has_next = false.
        JsonNode page1 = data("search=" + marker + "&size=2&page=1");
        assertThat(page1.at("/content").size()).isEqualTo(1);
        assertThat(page1.at("/has_next").asBoolean()).isFalse();

        // Exact boundary (size == matching rows) -> 3 rows, has_next = false.
        JsonNode exact = data("search=" + marker + "&size=3&page=0");
        assertThat(exact.at("/content").size()).isEqualTo(3);
        assertThat(exact.at("/has_next").asBoolean()).isFalse();

        // Prove no count query on log_entries_scoped is issued for text search, while non-search listing still counts.
        List<String> searchSql = captureHibernateSql(() -> data("search=" + marker + "&size=2&page=0"));
        assertThat(searchSql)
                .as("text search runs a select on log_entries_scoped")
                .anyMatch(LogSearchIT::isLogEntrySelectQuery);
        assertThat(searchSql)
                .as("text search runs no count query on log_entries_scoped")
                .noneMatch(LogSearchIT::isLogEntryCountQuery);

        List<String> listSql = captureHibernateSql(() -> {
            JsonNode listed = data("size=2&page=0");
            assertThat(listed.at("/total_elements").isNumber()).isTrue();
            assertThat(listed.at("/total_elements").asLong()).isGreaterThanOrEqualTo(3L);
            assertThat(listed.at("/total_pages").isNumber()).isTrue();
            assertThat(listed.at("/has_next").asBoolean()).isTrue();
        });
        assertThat(listSql)
                .as("non-search list runs a count query on log_entries_scoped")
                .anyMatch(LogSearchIT::isLogEntryCountQuery);
    }

    private static List<String> captureHibernateSql(Runnable action) {
        Logger sqlLogger = (Logger) LoggerFactory.getLogger("org.hibernate.SQL");
        Level previousLevel = sqlLogger.getLevel();
        boolean previousAdditive = sqlLogger.isAdditive();
        List<String> statements = new CopyOnWriteArrayList<>();
        AppenderBase<ILoggingEvent> appender = new AppenderBase<>() {
            @Override
            protected void append(ILoggingEvent event) {
                statements.add(event.getFormattedMessage());
            }
        };
        appender.start();
        sqlLogger.addAppender(appender);
        sqlLogger.setAdditive(false);
        sqlLogger.setLevel(Level.DEBUG);
        try {
            action.run();
            return List.copyOf(statements);
        } finally {
            sqlLogger.detachAppender(appender);
            appender.stop();
            sqlLogger.setAdditive(previousAdditive);
            sqlLogger.setLevel(previousLevel);
        }
    }

    private static boolean isLogEntrySelectQuery(String sql) {
        String normalized = sql.toLowerCase(Locale.ROOT);
        return normalized.startsWith("select") && normalized.contains("log_entries_scoped");
    }

    private static boolean isLogEntryCountQuery(String sql) {
        String normalized = sql.toLowerCase(Locale.ROOT);
        return normalized.contains("count(") && normalized.contains("log_entries_scoped");
    }

    /** As the application runs it: through the view, with its role (P11 / 8). */
    @Test
    void substringSearchUsesTheTrigramIndexes() {
        // A fixed day in the past, in a partition made here (kept: the used indexes are read back
        // from the catalog after the plan's transaction is rolled back, and an empty partition is
        // harmless to the other tests): the
        // plan must not depend on the wall clock, which decides whether "the last day" reaches
        // log_entries_default or a partition made after V33. 2001 is far from anything a test or
        // the maintenance job stores, so no row of that day sits in the default partition.
        ownerJdbc().queryForObject("select faultlens_ensure_log_partitions(date '2001-02-03', date '2001-02-03')",
                Integer.class);
        String plan = planAsApplication("""
                insert into log_entries (workspace_id, project_id, severity, message, raw_line, timestamp)
                select 1, 1, 'INFO', md5(i::text), md5(i::text) || ' raw', timestamptz '2001-02-03 12:00:00+00'
                  from generate_series(1, 20000) i;
                -- What autovacuum does later: until then new entries wait in an unsorted list of the index.
                select gin_clean_pending_list(c.oid) from pg_class c join pg_am a on a.oid = c.relam
                 where a.amname = 'gin' and c.relkind = 'i'
                """, """
                select * from log_entries_scoped where project_id = 1 and timestamp >= timestamptz '2001-02-03 00:00:00+00'
                   and timestamp < timestamptz '2001-02-04 00:00:00+00'
                   and (lower(message) like '%zqxw-term%' or lower(raw_line) like '%zqxw-term%')
                """);
        assertThat(plan).doesNotContain("Seq Scan");
        assertThat(plan).contains("log_entries_20010203").doesNotContain("log_entries_default");
        // Project-scoped GIN trigram indexes (V33). The index NAME depends on how the day's
        // partition came to exist (the V33 migration names them *_project_message_trgm_idx, the
        // maintenance function that creates a partition after V33 lets PostgreSQL name them, and
        // which partition holds "today" depends on the session/UTC date at the time), so assert
        // the definitions of the indexes the plan really used, not their names.
        java.util.List<String> usedIndexes = new java.util.ArrayList<>();
        java.util.regex.Matcher scans = java.util.regex.Pattern.compile("Bitmap Index Scan on (\\S+)").matcher(plan);
        while (scans.find()) {
            usedIndexes.add(scans.group(1));
        }
        // Only the log partition's indexes: the view also looks up `projects`, and that table's
        // statistics decide whether its index (V51) shows up as a bitmap scan too.
        java.util.List<String> definitions = usedIndexes.stream()
                .flatMap(name -> ownerJdbc().queryForList("select indexdef from pg_indexes"
                        + " where indexname = ? and tablename = 'log_entries_20010203'", String.class, name).stream())
                .toList();
        assertThat(definitions).isNotEmpty();
        assertThat(definitions).allSatisfy(def -> assertThat(def)
                .contains("USING gin").contains("gin_trgm_ops").contains("project_id"));
        assertThat(definitions).anyMatch(def -> def.contains("lower(message)"));
        assertThat(definitions).anyMatch(def -> def.contains("lower(raw_line)"));
    }

    /** Rows outside the pre-created days (very old, far future) land in the default partition. */
    @Test
    void theDefaultPartitionCarriesTheTrigramIndexesToo() {
        List<String> indexes = ownerJdbc().queryForList("""
                select pg_get_indexdef(x.indexrelid) from pg_index x
                 where x.indrelid = 'log_entries_default'::regclass and x.indisvalid
                """, String.class);
        assertThat(indexes).anyMatch(def -> def.contains("gin_trgm_ops") && def.contains("lower(message)"));
        assertThat(indexes).anyMatch(def -> def.contains("gin_trgm_ops") && def.contains("lower(raw_line)"));
    }
}
