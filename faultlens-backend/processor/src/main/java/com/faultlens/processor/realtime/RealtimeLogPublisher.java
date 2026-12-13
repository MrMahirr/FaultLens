package com.faultlens.processor.realtime;

import tools.jackson.databind.ObjectMapper;
import com.faultlens.common.dto.LogEntryDto;
import com.faultlens.common.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class RealtimeLogPublisher {
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    /**
     * Publishes a processed log entry to the realtime Redis channel of the current project.
     */
    public void publish(LogEntryDto entry) {
        try {
            redisTemplate.convertAndSend(RealtimeLogChannel.of(TenantContext.requireProjectId()),
                    objectMapper.writeValueAsString(entry));
        } catch (Exception ex) {
            log.error("Failed to publish realtime log entry {}", entry.getId(), ex);
        }
    }
}
