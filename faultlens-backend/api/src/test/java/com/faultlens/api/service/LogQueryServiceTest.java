package com.faultlens.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.faultlens.analyzer.repository.AnalysisRepository;
import com.faultlens.api.mapper.ApiDtoMapper;
import com.faultlens.api.redis.CacheService;
import com.faultlens.api.repository.UserAccountRepository;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.processor.repository.LogEntryRepository;
import com.faultlens.processor.repository.LogGroupRepository;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

class LogQueryServiceTest {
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
        LogQueryService service = new LogQueryService(
                entryRepository,
                mock(LogGroupRepository.class),
                mock(AnalysisRepository.class),
                cacheService,
                new ApiDtoMapper(),
                mock(LogGroupPresenter.class),
                mock(UserAccountRepository.class));

        Map<String, Long> stats = TenantContext.runAs(4L, 6L, () -> service.stats(30));

        assertThat(stats).containsEntry("ERROR", 2L);
        assertThat(stats).containsEntry("WARN", 3L);
        assertThat(stats).containsEntry("INFO", 0L);
        assertThat(stats).containsEntry("total", 5L);
    }
}
