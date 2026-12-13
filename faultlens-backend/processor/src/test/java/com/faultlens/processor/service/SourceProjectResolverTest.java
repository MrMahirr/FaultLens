package com.faultlens.processor.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.faultlens.common.tenant.TenantScope;
import java.sql.ResultSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class SourceProjectResolverTest {
    private static final String QUERY = "SELECT workspace_id, project_id FROM log_sources WHERE id = ?";

    @Test
    void cachesHitsUntilTtlExpires() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AtomicLong time = new AtomicLong(100L);
        configureFound(jdbc, 8L, 12L, 15L);
        SourceProjectResolver resolver = new SourceProjectResolver(jdbc, time::get, 50L, 10);

        assertThat(resolver.resolve(8L)).contains(new TenantScope(12L, 15L, false));
        assertThat(resolver.resolve(8L)).contains(new TenantScope(12L, 15L, false));
        verify(jdbc, times(1)).query(eq(QUERY), any(RowMapper.class), eq(8L));

        time.addAndGet(50L);
        assertThat(resolver.resolve(8L)).contains(new TenantScope(12L, 15L, false));
        verify(jdbc, times(2)).query(eq(QUERY), any(RowMapper.class), eq(8L));
    }

    @Test
    void doesNotCacheMisses() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AtomicInteger queryCount = new AtomicInteger();
        doAnswer(invocation -> {
            queryCount.incrementAndGet();
            return List.of();
        }).when(jdbc).query(eq(QUERY), any(RowMapper.class), eq(2L));
        SourceProjectResolver resolver = new SourceProjectResolver(jdbc, () -> 100L, 50L, 10);

        assertThat(resolver.resolve(2L)).isEmpty();
        assertThat(resolver.resolve(2L)).isEmpty();

        assertThat(queryCount.get()).isEqualTo(2);
    }

    @Test
    void evictsOldestEntriesWhenBoundIsReached() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        configureFound(jdbc, 1L, 1L, 11L);
        configureFound(jdbc, 2L, 1L, 12L);
        configureFound(jdbc, 3L, 1L, 13L);
        LongSupplier clock = () -> 100L;
        SourceProjectResolver resolver = new SourceProjectResolver(jdbc, clock, 500L, 2);

        resolver.resolve(1L);
        resolver.resolve(2L);
        resolver.resolve(3L);

        assertThat(resolver.cachedEntries()).isEqualTo(2);
        resolver.resolve(1L);
        verify(jdbc, times(2)).query(eq(QUERY), any(RowMapper.class), eq(1L));
    }

    private static void configureFound(JdbcTemplate jdbc, long sourceId, long workspaceId, long projectId)
            throws Exception {
        doAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            RowMapper<TenantScope> mapper = invocation.getArgument(1);
            ResultSet resultSet = mock(ResultSet.class);
            Mockito.when(resultSet.getLong(1)).thenReturn(workspaceId);
            Mockito.when(resultSet.getLong(2)).thenReturn(projectId);
            return List.of(mapper.mapRow(resultSet, 0));
        }).when(jdbc).query(eq(QUERY), any(RowMapper.class), eq(sourceId));
    }
}
