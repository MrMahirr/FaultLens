package com.faultlens.api.quota;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.faultlens.common.tenant.DailyLineQuota.Reservation;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

/** Without Redis (or without the limits) logs are accepted and nothing is reported as used up. */
class RedisDailyLineQuotaTest {
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final QuotaService limits = mock(QuotaService.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-03-10T23:59:30Z"), ZoneOffset.UTC);
    private final RedisDailyLineQuota quota = new RedisDailyLineQuota(redis, limits, clock);

    @Test
    void aReservationIsAcceptedWhenRedisIsDown() {
        when(redis.execute(any(RedisScript.class), anyList(), any(), any(), any()))
                .thenThrow(new RedisConnectionFailureException("down"));

        Reservation reservation = quota.reserve(1L, 5);

        assertThat(reservation.accepted()).isTrue();
        assertThat(reservation.day()).isNull();
        assertThat(reservation.retryAfterSeconds()).isEqualTo(30);
        quota.release(reservation); // nothing was counted, nothing to give back
    }

    @Test
    void aReservationIsAcceptedWhenTheLimitsCannotBeRead() {
        when(limits.limitsOf(1L)).thenThrow(new IllegalStateException("database down"));

        assertThat(quota.reserve(1L, 5).accepted()).isTrue();
    }

    @Test
    void nothingIsExhaustedAndTheUsageIsUnknownWhenRedisIsDown() {
        when(redis.opsForValue()).thenThrow(new RedisConnectionFailureException("down"));

        assertThat(quota.exhausted(Set.of(1L, 2L))).isEmpty();
        assertThat(quota.used(1L)).isEmpty();
    }

    @Test
    void addingFailsLoudlySoThatTheCallerKeepsItsCounts() {
        when(redis.execute(any(RedisScript.class), anyList(), any(), any()))
                .thenThrow(new RedisConnectionFailureException("down"));

        assertThatThrownBy(() -> quota.add(1L, 3)).isInstanceOf(RedisConnectionFailureException.class);
    }

    @Test
    void theCounterIsPerWorkspaceAndUtcDay() {
        assertThat(RedisDailyLineQuota.key(7L, LocalDate.of(2026, 3, 10)))
                .isEqualTo("faultlens:quota-lines:7:2026-03-10");
    }
}
