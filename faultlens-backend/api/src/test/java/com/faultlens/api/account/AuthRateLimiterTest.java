package com.faultlens.api.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faultlens.api.security.RateLimitExceededException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

class AuthRateLimiterTest {
    @SuppressWarnings("unchecked")
    @Test
    void executesAtomicScriptAndBucketsIpv6By64Prefix() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        AuthProperties props = new AuthProperties();
        props.setRegisterRateLimitPerHourPerIp(10);
        AuthRateLimiter limiter = new AuthRateLimiter(redis, props, new IdentityHasher("test-pepper"));

        when(redis.execute(any(RedisScript.class), anyList(), eq("3600")))
                .thenReturn(List.of(1L, 3600L))
                .thenReturn(List.of(11L, 1234L));

        limiter.checkRegisterIp("2001:db8:cafe:1111::1");

        assertThatThrownBy(() -> limiter.checkRegisterIp("2001:db8:cafe:1111:ffff::99"))
                .isInstanceOf(RateLimitExceededException.class)
                .satisfies(ex -> assertThat(((RateLimitExceededException) ex).getRetryAfterSeconds()).isEqualTo(1234L));

        ArgumentCaptor<List<String>> keysCaptor = ArgumentCaptor.forClass(List.class);
        verify(redis, org.mockito.Mockito.times(2))
                .execute(any(RedisScript.class), keysCaptor.capture(), eq("3600"));
        assertThat(keysCaptor.getAllValues().get(0))
                .containsExactly("faultlens:auth-rate:register-ip:2001:db8:cafe:1111:0:0:0:0/64");
        assertThat(keysCaptor.getAllValues().get(1))
                .containsExactly("faultlens:auth-rate:register-ip:2001:db8:cafe:1111:0:0:0:0/64");
    }

    @SuppressWarnings("unchecked")
    @Test
    void limitsEmailChangeRequestsPerAccount() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        AuthProperties props = new AuthProperties();
        props.setEmailChangeRateLimitPerHourPerUser(5);
        AuthRateLimiter limiter = new AuthRateLimiter(redis, props, new IdentityHasher("test-pepper"));
        when(redis.execute(any(RedisScript.class), eq(List.of("faultlens:auth-rate:email-change-user:42")), eq("3600")))
                .thenReturn(List.of(5L, 3600L))
                .thenReturn(List.of(6L, 900L));

        limiter.checkEmailChangeForUser(42L);

        assertThatThrownBy(() -> limiter.checkEmailChangeForUser(42L))
                .isInstanceOf(RateLimitExceededException.class)
                .satisfies(ex -> assertThat(((RateLimitExceededException) ex).getRetryAfterSeconds()).isEqualTo(900L));
    }

    @SuppressWarnings("unchecked")
    @Test
    void failsOpenWhenRedisIsUnavailable() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), anyList(), any()))
                .thenThrow(new RedisConnectionFailureException("down"));
        AuthProperties props = new AuthProperties();
        AuthRateLimiter limiter = new AuthRateLimiter(redis, props, new IdentityHasher("test-pepper"));

        assertThatCode(() -> limiter.checkRegisterIp("203.0.113.5")).doesNotThrowAnyException();
        assertThatCode(() -> limiter.checkForgotPasswordIp("203.0.113.5")).doesNotThrowAnyException();
        assertThatCode(() -> limiter.checkResetPasswordIp("203.0.113.5")).doesNotThrowAnyException();
        assertThatCode(() -> limiter.checkMailForEmail("alice@example.test")).doesNotThrowAnyException();
        assertThatCode(() -> limiter.checkEmailChangeForUser(7L)).doesNotThrowAnyException();
    }
}
