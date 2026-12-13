package com.faultlens.processor.service;

import com.faultlens.common.tenant.TenantKafkaHeaders;
import com.faultlens.common.tenant.TenantScope;
import java.util.Optional;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.stereotype.Component;

/** Resolves the project of Kafka records consistently across pipeline consumers. */
@Component
public class RecordTenantScopeResolver {
    private final SourceProjectResolver sourceProjectResolver;

    public RecordTenantScopeResolver(SourceProjectResolver sourceProjectResolver) {
        this.sourceProjectResolver = sourceProjectResolver;
    }

    /** Uses complete headers first and falls back to the authoritative source id for legacy records. */
    public Optional<TenantScope> resolve(ConsumerRecord<?, ?> record, Long sourceId) {
        if (record == null || record.value() == null) {
            return Optional.empty();
        }
        Optional<TenantScope> headerScope = TenantKafkaHeaders.read(record.headers(), record.value());
        if (headerScope.isPresent()) {
            return headerScope;
        }
        if (sourceId == null) {
            return Optional.empty();
        }
        return sourceProjectResolver.resolve(sourceId);
    }
}
