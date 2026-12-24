package com.faultlens.common.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import java.nio.charset.StandardCharsets;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.junit.jupiter.api.Test;

class TenantKafkaHeadersTest {
    @Test
    void roundTripsProjectIdentityWithoutPuttingItInEventPayload() {
        RecordHeaders headers = new RecordHeaders();
        TenantKafkaHeaders.write(headers, 11L, 22L);
        assertThat(TenantKafkaHeaders.read(headers)).contains(new TenantScope(11L, 22L, false));
        assertThat(TenantKafkaHeaders.read(headers, null)).isEmpty();
    }

    @Test
    void incompleteOrMalformedIdentityIsTreatedAsAbsent() {
        RecordHeaders headers = new RecordHeaders();
        headers.add(TenantKafkaHeaders.PROJECT_ID, "bad".getBytes(StandardCharsets.UTF_8));
        assertThat(TenantKafkaHeaders.read(headers)).isEmpty();
    }

    @Test
    void nullHeadersAndNullValuesAreAbsent() {
        assertThat(TenantKafkaHeaders.read(null)).isEmpty();
        RecordHeaders headers = new RecordHeaders();
        headers.add(TenantKafkaHeaders.WORKSPACE_ID, null);
        headers.add(TenantKafkaHeaders.PROJECT_ID, "22".getBytes(StandardCharsets.UTF_8));
        assertThat(TenantKafkaHeaders.read(headers)).isEmpty();
    }

    @Test
    void writeReplacesExistingPairAndNeverLeavesPartialIdentity() {
        RecordHeaders headers = new RecordHeaders();
        TenantKafkaHeaders.write(headers, 1L, 2L);
        TenantKafkaHeaders.write(headers, 3L, 4L);
        assertThat(TenantKafkaHeaders.read(headers)).contains(new TenantScope(3L, 4L, false));
        TenantKafkaHeaders.write(headers, null, 5L);
        assertThat(TenantKafkaHeaders.read(headers)).isEmpty();
        assertThat(headers.lastHeader(TenantKafkaHeaders.WORKSPACE_ID)).isNull();
        assertThat(headers.lastHeader(TenantKafkaHeaders.PROJECT_ID)).isNull();
    }
}
