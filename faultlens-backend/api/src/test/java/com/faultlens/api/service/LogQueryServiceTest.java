package com.faultlens.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faultlens.analyzer.repository.AnalysisRepository;
import com.faultlens.api.mapper.ApiDtoMapper;
import com.faultlens.api.redis.CacheService;
import com.faultlens.api.repository.UserAccountRepository;
import com.faultlens.common.dto.LogEntryDto;
import com.faultlens.common.dto.PagedResponse;
import com.faultlens.common.enums.Severity;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.processor.model.LogEntry;
import com.faultlens.processor.repository.LogEntryRepository;
import com.faultlens.processor.repository.LogGroupRepository;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.SliceImpl;

class LogQueryServiceTest {
    private static LogQueryService service(LogEntryRepository entryRepository, CacheService cacheService) {
        return new LogQueryService(
                entryRepository,
                mock(LogGroupRepository.class),
                mock(AnalysisRepository.class),
                cacheService,
                new ApiDtoMapper(),
                mock(LogGroupPresenter.class),
                mock(UserAccountRepository.class));
    }

    private static LogEntry logEntry(long id) {
        LogEntry entry = new LogEntry();
        entry.setId(id);
        entry.setProjectId(6L);
        entry.setSeverity(Severity.ERROR);
        entry.setMessage("Connection refused");
        entry.setTimestamp(Instant.parse("2026-12-15T10:00:00Z"));
        return entry;
    }

    @Test
    void statsReturnsAllSeveritiesAndTotalForRequestedWindow() {
        LogEntryRepository entryRepository = mock(LogEntryRepository.class);
        CacheService cacheService = mock(CacheService.class);
        when(entryRepository.countBySeverityGroupSince(eq(6L), any())).thenReturn(List.of(
                new Object[] {"ERROR", 2L},
                new Object[] {"WARN", 3L}
        ));
        when(cacheService.getStats(eq(30), any())).thenAnswer(invocation -> {
            Supplier<Map<String, Long>> supplier = invocation.getArgument(1);
            return supplier.get();
        });
        LogQueryService service = service(entryRepository, cacheService);

        Map<String, Long> stats = TenantContext.runAs(4L, 6L, () -> service.stats(30));

        assertThat(stats).containsEntry("ERROR", 2L);
        assertThat(stats).containsEntry("WARN", 3L);
        assertThat(stats).containsEntry("INFO", 0L);
        assertThat(stats).containsEntry("total", 5L);
    }

    @Test
    void listWithSearchUsesSliceWithoutTotalsAndPropagatesHasNext() {
        LogEntryRepository entryRepository = mock(LogEntryRepository.class);
        LogEntry entry = logEntry(1L);
        when(entryRepository.searchSlice(eq(6L), any(), any(Pageable.class)))
                .thenReturn(new SliceImpl<>(List.of(entry), PageRequest.of(0, 1), true));
        LogQueryService service = service(entryRepository, mock(CacheService.class));

        PagedResponse<LogEntryDto> response = TenantContext.runAs(4L, 6L,
                () -> service.list(null, null, null, null, "connection refused", 0, 1));

        assertThat(response.getContent()).hasSize(1);
        assertThat(response.getTotalElements()).isNull();
        assertThat(response.getTotalPages()).isNull();
        assertThat(response.isHasNext()).isTrue();
        assertThat(response.getPage()).isZero();
        assertThat(response.getSize()).isEqualTo(1);
        verify(entryRepository).searchSlice(eq(6L), any(), any(Pageable.class));
        verify(entryRepository, never()).search(eq(6L), any(), any(Pageable.class));
    }

    @Test
    void listWithoutSearchOrWithBlankSearchKeepsExactTotals() {
        LogEntryRepository entryRepository = mock(LogEntryRepository.class);
        LogEntry entry = logEntry(2L);
        when(entryRepository.search(eq(6L), any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(entry), PageRequest.of(0, 1), 3));
        LogQueryService service = service(entryRepository, mock(CacheService.class));

        PagedResponse<LogEntryDto> noSearch = TenantContext.runAs(4L, 6L,
                () -> service.list(null, null, null, null, null, 0, 1));
        PagedResponse<LogEntryDto> blankSearch = TenantContext.runAs(4L, 6L,
                () -> service.list(null, null, null, null, "   ", 0, 1));

        for (PagedResponse<LogEntryDto> response : List.of(noSearch, blankSearch)) {
            assertThat(response.getTotalElements()).isEqualTo(3L);
            assertThat(response.getTotalPages()).isEqualTo(3);
            assertThat(response.isHasNext()).isTrue();
        }
        verify(entryRepository, never()).searchSlice(eq(6L), any(), any(Pageable.class));
    }
}
