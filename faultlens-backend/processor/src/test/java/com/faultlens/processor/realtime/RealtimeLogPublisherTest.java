package com.faultlens.processor.realtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.faultlens.common.dto.LogEntryDto;
import com.faultlens.common.tenant.TenantContext;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.ObjectMapper;

class RealtimeLogPublisherTest {
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final RealtimeLogPublisher publisher = new RealtimeLogPublisher(redis, new ObjectMapper());
    private final LogEntryDto entry = LogEntryDto.builder().id(5L).message("boom").build();

    @Test
    void publishesOnTheChannelOfTheCurrentProject() {
        TenantContext.runAs(3L, 8L, () -> publisher.publish(entry));

        verify(redis).convertAndSend(eq("log-realtime:8"), anyString());
    }

    @Test
    void publishesNothingWithoutAProject() {
        publisher.publish(entry);

        verifyNoInteractions(redis);
    }

    @Test
    void theProjectIsReadBackFromTheChannel() {
        assertThat(RealtimeLogChannel.projectId(RealtimeLogChannel.of(8L))).hasValue(8L);
        for (String channel : new String[] {"log-realtime", "log-realtime:", "log-realtime:0", "log-realtime:x",
                "log-realtime:8:9", "log-realtime:*", "other:8"}) {
            assertThat(RealtimeLogChannel.projectId(channel)).as(channel).isEmpty();
        }
    }
}
