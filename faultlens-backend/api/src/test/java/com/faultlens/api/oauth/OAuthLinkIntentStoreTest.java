package com.faultlens.api.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faultlens.api.exception.ServiceUnavailableException;
import com.faultlens.api.security.RefreshCookieFactory;
import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

class OAuthLinkIntentStoreTest {
    private StringRedisTemplate redis;
    private ValueOperations<String, String> valueOps;
    private OAuthLinkIntentStore store;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        valueOps = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(valueOps);
        store = new OAuthLinkIntentStore(
                redis,
                new OAuthCookieFactory(new RefreshCookieFactory(true, Duration.ofDays(7))));
    }

    @Test
    void createStoresUserIdAndSessionEpochAndConsumeRestoresBoth() {
        String intent = store.create(42L, 7L);

        ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
        verify(valueOps).set(keyCaptor.capture(), eq("42:7"), eq(OAuthLinkIntentStore.TTL));
        when(valueOps.getAndDelete(keyCaptor.getValue())).thenReturn("42:7");

        Optional<OAuthLinkIntentStore.LinkIntent> consumed = store.consume(intent);
        assertThat(consumed).contains(new OAuthLinkIntentStore.LinkIntent(42L, 7L));
    }

    @Test
    void createFailsClosedWhenRedisIsUnavailable() {
        doThrow(new RedisConnectionFailureException("down"))
                .when(valueOps).set(anyString(), eq("42:7"), eq(OAuthLinkIntentStore.TTL));

        assertThatThrownBy(() -> store.create(42L, 7L))
                .isInstanceOf(ServiceUnavailableException.class)
                .hasFieldOrPropertyWithValue("errorCode", OAuthErrorCodes.OAUTH_UNAVAILABLE);
    }

    @Test
    void consumeRejectsMalformedEntriesWithoutEpoch() {
        when(valueOps.getAndDelete(any())).thenReturn("42");

        assertThat(store.consume("some-intent")).isEmpty();
    }
}
