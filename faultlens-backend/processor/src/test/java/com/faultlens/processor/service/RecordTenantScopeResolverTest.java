package com.faultlens.processor.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faultlens.common.tenant.TenantKafkaHeaders;
import com.faultlens.common.tenant.TenantScope;
import java.util.Optional;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.junit.jupiter.api.Test;

class RecordTenantScopeResolverTest {
    private final SourceProjectResolver sources = mock(SourceProjectResolver.class);
    private final RecordTenantScopeResolver resolver = new RecordTenantScopeResolver(sources);

    @Test
    void completeHeadersTakePrecedenceOverTheSourceFallback() {
        RecordHeaders headers = new RecordHeaders();
        TenantKafkaHeaders.write(headers, 1L, 2L);
        ConsumerRecord<String, String> record = new ConsumerRecord<>("topic", 0, 0L, null, "payload");
        headers.forEach(header -> record.headers().add(header));

        assertThat(resolver.resolve(record, 99L)).contains(new TenantScope(1L, 2L, false));
    }

    @Test
    void absentHeadersResolveThroughTheSourceAndTombstonesAreAbsent() {
        when(sources.resolve(9L)).thenReturn(Optional.of(new TenantScope(4L, 5L, false)));
        ConsumerRecord<String, String> legacy = new ConsumerRecord<>("topic", 0, 0L, null, "payload");
        ConsumerRecord<String, String> tombstone = new ConsumerRecord<>("topic", 0, 1L, null, null);

        assertThat(resolver.resolve(legacy, 9L)).contains(new TenantScope(4L, 5L, false));
        assertThat(resolver.resolve(tombstone, 9L)).isEmpty();
        verify(sources).resolve(9L);
    }
}
