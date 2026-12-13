package com.faultlens.analyzer.kafka;

import com.faultlens.analyzer.model.Analysis;
import com.faultlens.analyzer.repository.AnalysisRepository;
import com.faultlens.analyzer.service.AnalyzerService;
import com.faultlens.common.dto.LogEntryDto;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.common.tenant.TenantScope;
import com.faultlens.processor.service.RecordTenantScopeResolver;
import io.micrometer.core.instrument.Metrics;
import java.time.Instant;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class LogErrorConsumer {
    private final AnalyzerService analyzerService;
    private final AnalysisRepository analysisRepository;
    private final AnalysisThrottle throttle;
    private final RecordTenantScopeResolver scopeResolver;

    /** Consumes error logs in their project scope and throttles automatic analysis per project. */
    @KafkaListener(topics = "log-errors", groupId = "faultlens-analyzer", containerFactory = "logEntryKafkaListenerContainerFactory")
    public void consume(ConsumerRecord<String, LogEntryDto> record) {
        LogEntryDto entry = record.value();
        Optional<TenantScope> scope = scopeResolver.resolve(record, entry == null ? null : entry.getSourceId());
        if (scope.isEmpty()) {
            log.warn("Skipping log-error record without a resolvable project (tombstone={})", entry == null);
            Metrics.counter("faultlens.kafka.unresolvable_tenant", "topic", "log-errors").increment();
            return;
        }
        TenantContext.runAs(scope.get().workspaceId(), scope.get().projectId(), () -> process(entry));
    }

    private void process(LogEntryDto entry) {
        Long groupId = entry.getGroupId();
        long projectId = TenantContext.requireProjectId();
        if (groupId != null) {
            if (analysedWithinWindow(projectId, groupId)) {
                return;
            }
            if (!throttle.tryAcquire(projectId, groupId)) {
                log.debug("Group {} in project {} is being or was just analysed", groupId, projectId);
                return;
            }
        }
        analyzerService.analyze(entry);
    }

    private boolean analysedWithinWindow(long projectId, Long groupId) {
        Optional<Analysis> lastAnalysis =
                analysisRepository.findFirstByProjectIdAndLogGroupIdOrderByAnalyzedAtDesc(projectId, groupId);
        Instant windowStart = Instant.now().minus(AnalysisThrottle.WINDOW);
        return lastAnalysis.isPresent() && lastAnalysis.get().getAnalyzedAt().isAfter(windowStart);
    }
}
