package com.faultlens.api.redis;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import com.faultlens.common.tenant.TenantContext;
import java.time.Duration;
import java.util.Map;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@RequiredArgsConstructor
public class CacheService {
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    /**
     * Returns cached dashboard stats or computes and stores them for five minutes.
     */
    public Map<String, Long> getStats(String sourceId, String window, Supplier<Map<String, Long>> supplier) {
        return getStatsByKey("%s:%s".formatted(sourceId == null ? "all" : sourceId, window), supplier);
    }

    /**
     * Returns cached stats for a window in minutes.
     */
    public Map<String, Long> getStats(int windowMinutes, Supplier<Map<String, Long>> supplier) {
        return getStatsByKey(Integer.toString(windowMinutes), supplier);
    }

    private Map<String, Long> getStatsByKey(String suffix, Supplier<Map<String, Long>> supplier) {
        // Outside the try: without a project there is no value that may be shown, not even a live one.
        String key = "faultlens:stats:%d:%s".formatted(TenantContext.requireProjectId(), suffix);
        try {
            String cached = redisTemplate.opsForValue().get(key);
            if (cached != null) {
                return objectMapper.readValue(cached, new TypeReference<>() {});
            }
            Map<String, Long> value = supplier.get();
            redisTemplate.opsForValue().set(key, objectMapper.writeValueAsString(value), Duration.ofMinutes(5));
            return value;
        } catch (Exception ex) {
            log.warn("Stats cache failed, using live value", ex);
            return supplier.get();
        }
    }
}
