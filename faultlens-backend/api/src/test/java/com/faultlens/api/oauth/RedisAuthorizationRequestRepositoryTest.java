package com.faultlens.api.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faultlens.api.security.RefreshCookieFactory;
import jakarta.servlet.http.Cookie;
import java.time.Duration;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.core.endpoint.PkceParameterNames;
import org.springframework.security.oauth2.core.oidc.endpoint.OidcParameterNames;
import tools.jackson.databind.ObjectMapper;

/**
 * Unit tests for stateless JSON serialization, single-use GETDEL removal, cookie attributes, and
 * fail-closed Redis outage handling in {@link RedisAuthorizationRequestRepository}.
 */
class RedisAuthorizationRequestRepositoryTest {
    private StringRedisTemplate redis;
    private ValueOperations<String, String> valueOps;
    private RedisAuthorizationRequestRepository repository;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        valueOps = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(valueOps);
        repository = new RedisAuthorizationRequestRepository(
                redis,
                new ObjectMapper(),
                new OAuthCookieFactory(new RefreshCookieFactory(true, Duration.ofDays(7))));
    }

    @Test
    void savesAsJsonWithPkceNonceAndLinkUserIdAndRemovesAtomically() {
        OAuth2AuthorizationRequest authReq = OAuth2AuthorizationRequest.authorizationCode()
                .authorizationUri("https://accounts.google.com/o/oauth2/v2/auth")
                .clientId("client-1")
                .redirectUri("https://api.example.com/api/v1/auth/oauth2/callback/google")
                .scopes(Set.of("openid", "email", "profile"))
                .state("state-abc")
                .additionalParameters(p -> {
                    p.put(PkceParameterNames.CODE_CHALLENGE, "chal-1");
                    p.put(PkceParameterNames.CODE_CHALLENGE_METHOD, "S256");
                    p.put(OidcParameterNames.NONCE, "nonce-hash-1");
                })
                .attributes(a -> {
                    a.put(OAuth2ParameterNames.REGISTRATION_ID, "google");
                    a.put(PkceParameterNames.CODE_VERIFIER, "verifier-secret");
                    a.put(OidcParameterNames.NONCE, "raw-nonce-1");
                    a.put(RedisAuthorizationRequestRepository.LINK_USER_ID_ATTRIBUTE, 77L);
                    a.put(RedisAuthorizationRequestRepository.LINK_EPOCH_ATTRIBUTE, 4L);
                })
                .build();

        MockHttpServletRequest saveReq = new MockHttpServletRequest();
        MockHttpServletResponse saveResp = new MockHttpServletResponse();
        repository.saveAuthorizationRequest(authReq, saveReq, saveResp);

        String setCookie = saveResp.getHeader(HttpHeaders.SET_COOKIE);
        assertThat(setCookie)
                .contains("fl_oauth_state=")
                .contains("HttpOnly")
                .contains("Secure")
                .contains("SameSite=Lax")
                .contains("Path=/api/v1/auth/oauth2")
                .contains("Max-Age=300");

        ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> jsonCaptor = ArgumentCaptor.forClass(String.class);
        verify(valueOps).set(keyCaptor.capture(), jsonCaptor.capture(), eq(Duration.ofMinutes(5)));
        assertThat(keyCaptor.getValue()).startsWith(RedisAuthorizationRequestRepository.KEY_PREFIX);
        assertThat(jsonCaptor.getValue()).startsWith("{").contains("verifier-secret").contains("raw-nonce-1");

        String cookieVal = setCookie.substring("fl_oauth_state=".length(), setCookie.indexOf(';'));
        when(valueOps.getAndDelete(keyCaptor.getValue())).thenReturn(jsonCaptor.getValue());

        MockHttpServletRequest cbReq = new MockHttpServletRequest();
        cbReq.setCookies(new Cookie(RedisAuthorizationRequestRepository.COOKIE_NAME, cookieVal));
        MockHttpServletResponse cbResp = new MockHttpServletResponse();

        OAuth2AuthorizationRequest restored = repository.removeAuthorizationRequest(cbReq, cbResp);

        assertThat(restored).isNotNull();
        assertThat(restored.getState()).isEqualTo("state-abc");
        assertThat(restored.<String>getAttribute(PkceParameterNames.CODE_VERIFIER)).isEqualTo("verifier-secret");
        assertThat(restored.<String>getAttribute(OidcParameterNames.NONCE)).isEqualTo("raw-nonce-1");
        assertThat(cbReq.getAttribute(RedisAuthorizationRequestRepository.LINK_USER_ID_ATTRIBUTE)).isEqualTo(77L);
        assertThat(cbReq.getAttribute(RedisAuthorizationRequestRepository.LINK_EPOCH_ATTRIBUTE)).isEqualTo(4L);
        assertThat(cbResp.getHeader(HttpHeaders.SET_COOKIE)).contains("fl_oauth_state=").contains("Max-Age=0");
    }

    @Test
    void saveFailsClosedWhenRedisIsDown() {
        when(redis.opsForValue()).thenThrow(new RedisConnectionFailureException("down"));
        OAuth2AuthorizationRequest authReq = OAuth2AuthorizationRequest.authorizationCode()
                .authorizationUri("https://accounts.google.com/o/oauth2/v2/auth")
                .clientId("client-1")
                .redirectUri("https://api.example.com/api/v1/auth/oauth2/callback/google")
                .state("s1")
                .build();

        assertThatThrownBy(() -> repository.saveAuthorizationRequest(
                authReq, new MockHttpServletRequest(), new MockHttpServletResponse()))
                .isInstanceOf(OAuthRedirectException.class)
                .extracting(ex -> ((OAuthRedirectException) ex).getErrorCode())
                .isEqualTo(OAuthErrorCodes.OAUTH_UNAVAILABLE);
    }

    @Test
    void removeFailsClosedWithOAuthUnavailableWhenRedisIsDown() {
        when(valueOps.getAndDelete(anyString())).thenThrow(new RedisConnectionFailureException("down"));
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setCookies(new Cookie(RedisAuthorizationRequestRepository.COOKIE_NAME, "some-key"));

        assertThatThrownBy(() -> repository.removeAuthorizationRequest(req, new MockHttpServletResponse()))
                .isInstanceOf(OAuth2AuthenticationException.class)
                .extracting(ex -> ((OAuth2AuthenticationException) ex).getError().getErrorCode())
                .isEqualTo(OAuthErrorCodes.INTERNAL_UNAVAILABLE);
    }
}
