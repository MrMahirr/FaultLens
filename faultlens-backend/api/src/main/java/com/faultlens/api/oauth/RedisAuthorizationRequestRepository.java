package com.faultlens.api.oauth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.client.web.AuthorizationRequestRepository;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Stateless Redis-backed {@link AuthorizationRequestRepository} (P11 / 15).
 *
 * <p>The serialized authorization request (including PKCE {@code code_verifier}, OIDC {@code nonce},
 * {@code state}, and any account-link user id) is kept in Redis for 5 minutes under the SHA-256 of
 * a random 32-byte key carried by the {@code fl_oauth_state} cookie ({@code HttpOnly},
 * {@code SameSite=Lax}, {@code Path=/api/v1/auth/oauth2}).
 *
 * <p>Serialization uses an explicit flat JSON record (never Java native deserialization). Removal
 * is atomic {@code GETDEL} so a {@code state} can never be replayed, and any Redis outage fails
 * closed with {@code OAUTH_UNAVAILABLE}.
 */
@Slf4j
@Component
public class RedisAuthorizationRequestRepository
        implements AuthorizationRequestRepository<OAuth2AuthorizationRequest> {
    public static final String COOKIE_NAME = OAuthCookieFactory.STATE_COOKIE_NAME;
    public static final String COOKIE_PATH = OAuthCookieFactory.COOKIE_PATH;
    public static final String LINK_USER_ID_ATTRIBUTE = "fl_link_user_id";
    public static final String LINK_EPOCH_ATTRIBUTE = "fl_link_epoch";

    static final String KEY_PREFIX = "faultlens:oauth-authz-req:";
    static final Duration TTL = Duration.ofMinutes(5);
    private static final int KEY_BYTES = 32;

    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;
    private final OAuthCookieFactory oauthCookies;
    private final SecureRandom random = new SecureRandom();

    public RedisAuthorizationRequestRepository(
            StringRedisTemplate redis,
            ObjectMapper objectMapper,
            OAuthCookieFactory oauthCookies) {
        this.redis = redis;
        this.objectMapper = objectMapper;
        this.oauthCookies = oauthCookies;
    }

    @Override
    public OAuth2AuthorizationRequest loadAuthorizationRequest(HttpServletRequest request) {
        String cookieKey = readCookie(request);
        if (cookieKey == null || cookieKey.isBlank()) {
            return null;
        }
        String json;
        try {
            json = redis.opsForValue().get(redisKey(cookieKey));
        } catch (RuntimeException ex) {
            log.warn("OAuth authorization request store unavailable on load (Redis)");
            throw unavailableAuthException(ex);
        }
        return deserialize(json, null);
    }

    @Override
    public void saveAuthorizationRequest(
            OAuth2AuthorizationRequest authorizationRequest,
            HttpServletRequest request,
            HttpServletResponse response) {
        if (authorizationRequest == null) {
            String existingKey = readCookie(request);
            clearCookie(response);
            if (existingKey != null && !existingKey.isBlank()) {
                try {
                    redis.delete(redisKey(existingKey));
                } catch (RuntimeException ex) {
                    log.warn("Could not delete cleared OAuth authorization request (Redis)");
                }
            }
            return;
        }

        byte[] bytes = new byte[KEY_BYTES];
        random.nextBytes(bytes);
        String cookieKey = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        String payload = serialize(authorizationRequest);

        try {
            redis.opsForValue().set(redisKey(cookieKey), payload, TTL);
        } catch (RuntimeException ex) {
            log.warn("OAuth authorization request store unavailable on save (Redis)");
            throw new OAuthRedirectException(
                    OAuthErrorCodes.OAUTH_UNAVAILABLE, "OAuth state store unavailable", ex);
        }

        response.addHeader(HttpHeaders.SET_COOKIE, oauthCookies.build(COOKIE_NAME, cookieKey, TTL));
    }

    @Override
    public OAuth2AuthorizationRequest removeAuthorizationRequest(
            HttpServletRequest request, HttpServletResponse response) {
        String cookieKey = readCookie(request);
        clearCookie(response);
        if (cookieKey == null || cookieKey.isBlank()) {
            return null;
        }
        String json;
        try {
            json = redis.opsForValue().getAndDelete(redisKey(cookieKey));
        } catch (RuntimeException ex) {
            log.warn("OAuth authorization request store unavailable on remove (Redis)");
            throw unavailableAuthException(ex);
        }
        return deserialize(json, request);
    }

    private String serialize(OAuth2AuthorizationRequest req) {
        Map<String, String> additional = new HashMap<>();
        req.getAdditionalParameters().forEach((k, v) -> {
            if (k != null && v != null) {
                additional.put(k, String.valueOf(v));
            }
        });
        Map<String, String> attrs = new HashMap<>();
        Long linkUserId = null;
        Long linkEpoch = null;
        for (Map.Entry<String, Object> entry : req.getAttributes().entrySet()) {
            if (LINK_USER_ID_ATTRIBUTE.equals(entry.getKey()) && entry.getValue() instanceof Number n) {
                linkUserId = n.longValue();
            } else if (LINK_EPOCH_ATTRIBUTE.equals(entry.getKey()) && entry.getValue() instanceof Number n) {
                linkEpoch = n.longValue();
            } else if (entry.getKey() != null && entry.getValue() != null) {
                attrs.put(entry.getKey(), String.valueOf(entry.getValue()));
            }
        }
        StoredAuthorizationRequest stored = new StoredAuthorizationRequest(
                req.getAuthorizationUri(),
                req.getClientId(),
                req.getRedirectUri(),
                req.getScopes() == null ? Set.of() : new LinkedHashSet<>(req.getScopes()),
                req.getState(),
                req.getAuthorizationRequestUri(),
                additional,
                attrs,
                linkUserId,
                linkEpoch);
        return objectMapper.writeValueAsString(stored);
    }

    private OAuth2AuthorizationRequest deserialize(String json, HttpServletRequest request) {
        if (json == null || json.isBlank()) {
            return null;
        }
        StoredAuthorizationRequest stored;
        try {
            stored = objectMapper.readValue(json, StoredAuthorizationRequest.class);
        } catch (RuntimeException ex) {
            log.warn("Failed to deserialize OAuth authorization request");
            return null;
        }
        if (stored == null || stored.authorizationUri() == null || stored.clientId() == null) {
            return null;
        }
        if (request != null && stored.linkUserId() != null) {
            request.setAttribute(LINK_USER_ID_ATTRIBUTE, stored.linkUserId());
        }
        if (request != null && stored.linkEpoch() != null) {
            request.setAttribute(LINK_EPOCH_ATTRIBUTE, stored.linkEpoch());
        }
        return OAuth2AuthorizationRequest.authorizationCode()
                .authorizationUri(stored.authorizationUri())
                .clientId(stored.clientId())
                .redirectUri(stored.redirectUri())
                .scopes(stored.scopes() == null ? Set.of() : stored.scopes())
                .state(stored.state())
                .authorizationRequestUri(stored.authorizationRequestUri())
                .additionalParameters(params -> {
                    if (stored.additionalParameters() != null) {
                        params.putAll(stored.additionalParameters());
                    }
                })
                .attributes(attrs -> {
                    if (stored.attributes() != null) {
                        attrs.putAll(stored.attributes());
                    }
                    if (stored.linkUserId() != null) {
                        attrs.put(LINK_USER_ID_ATTRIBUTE, stored.linkUserId());
                    }
                    if (stored.linkEpoch() != null) {
                        attrs.put(LINK_EPOCH_ATTRIBUTE, stored.linkEpoch());
                    }
                })
                .build();
    }

    private static String redisKey(String cookieKey) {
        return KEY_PREFIX + OAuthLinkIntentStore.sha256(cookieKey);
    }

    private static String readCookie(HttpServletRequest request) {
        return OAuthCookieFactory.read(request, COOKIE_NAME);
    }

    private void clearCookie(HttpServletResponse response) {
        response.addHeader(HttpHeaders.SET_COOKIE, oauthCookies.clearState());
    }

    private static OAuth2AuthenticationException unavailableAuthException(RuntimeException cause) {
        return new OAuth2AuthenticationException(
                new OAuth2Error(OAuthErrorCodes.INTERNAL_UNAVAILABLE, "OAuth state store unavailable", null),
                cause);
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record StoredAuthorizationRequest(
            String authorizationUri,
            String clientId,
            String redirectUri,
            Set<String> scopes,
            String state,
            String authorizationRequestUri,
            Map<String, String> additionalParameters,
            Map<String, String> attributes,
            Long linkUserId,
            Long linkEpoch) {
    }
}
