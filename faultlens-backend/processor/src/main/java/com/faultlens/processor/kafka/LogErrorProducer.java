package com.faultlens.processor.kafka;

import com.faultlens.common.dto.LogEntryDto;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.common.tenant.TenantKafkaHeaders;
import io.micrometer.core.instrument.Metrics;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class LogErrorProducer {
    private final KafkaTemplate<String, LogEntryDto> logEntryKafkaTemplate;

    /**
     * Publishes error logs for analyzer processing and realtime UI.
     */
    public void send(LogEntryDto entry) {
        ProducerRecord<String, LogEntryDto> record = new ProducerRecord<>("log-errors", String.valueOf(entry.getGroupId()), entry);
        var scope = TenantContext.current();
        if (scope != null && scope.projectId() != null) {
            TenantKafkaHeaders.write(record.headers(), scope.workspaceId(), scope.projectId());
        }
        logEntryKafkaTemplate.send(record)
                .whenComplete((result, ex) -> {
                    if (ex != null) {
                        log.error("Failed to send error log {}", entry.getId(), ex);
                        Metrics.counter("faultlens.processor.after_commit_failures", "stage", "error-queue").increment();
                    }
                });
    }
}
