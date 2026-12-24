package com.faultlens.api.kafka;

import com.faultlens.api.service.AlarmDispatcherService;
import com.faultlens.common.dto.AnalysisResultDto;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.common.tenant.TenantScope;
import com.faultlens.processor.service.RecordTenantScopeResolver;
import io.micrometer.core.instrument.Metrics;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.context.annotation.Lazy;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class AnalysisEventListener {
    private final AlarmDispatcherService alarmDispatcherService;
    private final AlarmCooldown cooldown;
    private final RecordTenantScopeResolver scopeResolver;

    public AnalysisEventListener(@Lazy AlarmDispatcherService alarmDispatcherService, AlarmCooldown cooldown,
                                 RecordTenantScopeResolver scopeResolver) {
        this.alarmDispatcherService = alarmDispatcherService;
        this.cooldown = cooldown;
        this.scopeResolver = scopeResolver;
    }

    /** Resolves record scope with the same header/source rules as the analyzer consumer. */
    @KafkaListener(topics = "log-analysis", groupId = "faultlens-api-alarms", containerFactory = "analysisKafkaListenerContainerFactory")
    public void consume(ConsumerRecord<String, AnalysisResultDto> record) {
        AnalysisResultDto analysis = record.value();
        Optional<TenantScope> scope = scopeResolver.resolve(record, analysis == null ? null : analysis.getSourceId());
        if (scope.isEmpty()) {
            log.warn("Skipping analysis record without a resolvable project (tombstone={})", analysis == null);
            Metrics.counter("faultlens.kafka.unresolvable_tenant", "topic", "log-analysis").increment();
            return;
        }
        TenantContext.runAs(scope.get().workspaceId(), scope.get().projectId(), () -> dispatch(analysis));
    }

    private void dispatch(AnalysisResultDto analysis) {
        log.debug("Received analysis result from Kafka: {}", analysis.getId());
        long projectId = TenantContext.requireProjectId();
        if (!cooldown.tryAcquire(projectId, analysis.getLogGroupId())) {
            log.debug("Alarm for group {} in project {} suppressed: cooldown active", analysis.getLogGroupId(), projectId);
            return;
        }
        alarmDispatcherService.dispatchAlarm(analysis);
    }
}
