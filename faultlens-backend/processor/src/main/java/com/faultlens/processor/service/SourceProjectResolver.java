package com.faultlens.processor.service;

import com.faultlens.common.tenant.TenantContext;
import com.faultlens.common.tenant.TenantScope;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Optional;
import java.util.function.LongSupplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Resolves legacy in-flight messages by source while avoiding a database lookup per event. */
@Component
public class SourceProjectResolver {
    private static final long TTL_NANOS = Duration.ofMinutes(5).toNanos();
    private static final int MAX_ENTRIES = 10_000;
    private final JdbcTemplate jdbc;
    private final LongSupplier clock;
    private final long ttlNanos;
    private final int maxEntries;
    private final LinkedHashMap<Long, Cached> cache = new LinkedHashMap<>(128, .75f, true);

    @Autowired
    public SourceProjectResolver(JdbcTemplate jdbc) {
        this(jdbc, System::nanoTime, TTL_NANOS, MAX_ENTRIES);
    }

    SourceProjectResolver(JdbcTemplate jdbc, LongSupplier clock, long ttlNanos, int maxEntries) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.ttlNanos = ttlNanos;
        this.maxEntries = maxEntries;
    }

    public Optional<TenantScope> resolve(long sourceId) {
        synchronized (cache) {
            Cached cached = cache.get(sourceId);
            if (cached != null && clock.getAsLong() - cached.cachedAt < ttlNanos) {
                return Optional.of(cached.scope);
            }
            cache.remove(sourceId);
        }
        TenantScope found = TenantContext.runAsSystem("resolve legacy source tenant", () -> {
            // Deliberately without a project: the project is what is being looked up (P11 / 7).
            var rows = jdbc.query("SELECT workspace_id, project_id FROM log_sources WHERE id = ?", (rs, row) ->
                    new TenantScope(rs.getLong(1), rs.getLong(2), false), sourceId);
            return rows.isEmpty() ? null : rows.getFirst();
        });
        if (found != null) synchronized (cache) {
            cache.put(sourceId, new Cached(found, clock.getAsLong()));
            while (cache.size() > maxEntries) cache.remove(cache.keySet().iterator().next());
        }
        return Optional.ofNullable(found);
    }

    int cachedEntries() {
        synchronized (cache) {
            return cache.size();
        }
    }

    private record Cached(TenantScope scope, long cachedAt) { }
}
