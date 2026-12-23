package com.faultlens.api.oauth;

import com.faultlens.api.account.AuthProperties;
import com.faultlens.api.account.AuthRateLimiter;
import com.faultlens.api.account.ClientIpResolver;
import com.faultlens.api.security.RateLimitExceededException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.FormHttpMessageConverter;
import org.springframework.security.config.ObjectPostProcessor;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.config.oauth2.client.CommonOAuth2Provider;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.endpoint.RestClientAuthorizationCodeTokenResponseClient;
import org.springframework.security.oauth2.client.http.OAuth2ErrorResponseErrorHandler;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.ClientRegistrations;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestRedirectFilter;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.NullSecurityContextRepository;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.client.RestClient;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Conditional Google OIDC Authorization Code + PKCE wiring (P11 / 15).
 *
 * <p>Activated <strong>only</strong> when both {@code faultlens.auth.google-client-id} and
 * {@code faultlens.auth.google-client-secret} are non-blank. When either is blank, no
 * {@link ClientRegistrationRepository} or OAuth2 {@link SecurityFilterChain} bean is registered,
 * {@code /api/v1/auth/oauth2/**} falls through to MVC and returns {@code 404}, and
 * {@code GET /api/v1/auth/config} reports {@code google_enabled=false}.
 */
@Slf4j
@Configuration
@Conditional(GoogleLoginConfig.GoogleLoginEnabledCondition.class)
public class GoogleLoginConfig {
    public static final String AUTHORIZE_BASE_URI = "/api/v1/auth/oauth2/authorize";
    public static final String CALLBACK_PATH_PREFIX = "/api/v1/auth/oauth2/callback";
    public static final String CALLBACK_BASE_URI = CALLBACK_PATH_PREFIX + "/*";
    public static final String GOOGLE_CALLBACK_PATH = CALLBACK_PATH_PREFIX + "/" + UserIdentity.PROVIDER_GOOGLE;
    public static final String MODE_PARAM = "mode";
    public static final String LINK_MODE = "link";

    static final String RESOLVED_LINK_INTENT_ATTR = GoogleLoginConfig.class.getName() + ".LINK_INTENT";

    private static final RequestMatcher AUTHORIZE_MATCHER =
            PathPatternRequestMatcher.withDefaults().matcher(AUTHORIZE_BASE_URI + "/{registrationId}");

    /** Condition matching only when both Google client id and client secret are non-blank. */
    public static final class GoogleLoginEnabledCondition implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            String clientId = context.getEnvironment().getProperty("faultlens.auth.google-client-id");
            String clientSecret = context.getEnvironment().getProperty("faultlens.auth.google-client-secret");
            return clientId != null && !clientId.isBlank()
                    && clientSecret != null && !clientSecret.isBlank();
        }
    }

    @Bean
    public ClientRegistrationRepository clientRegistrationRepository(AuthProperties authProperties) {
        String apiPublicUrl = requireHttpsOrLocalhost(
                authProperties.getApiPublicUrl(), "faultlens.auth.api-public-url");
        String redirectUri = apiPublicUrl + GOOGLE_CALLBACK_PATH;
        String issuerOverride = authProperties.getGoogleIssuerUri();

        ClientRegistration.Builder builder;
        if (issuerOverride != null && !issuerOverride.isBlank()) {
            String validatedIssuer = requireHttpsOrLocalhost(issuerOverride, "faultlens.auth.google-issuer-uri");
            builder = ClientRegistrations.fromOidcIssuerLocation(validatedIssuer)
                    .registrationId(UserIdentity.PROVIDER_GOOGLE);
        } else {
            // Uses Google's standard OIDC endpoints without making an outbound network call at startup.
            builder = CommonOAuth2Provider.GOOGLE.getBuilder(UserIdentity.PROVIDER_GOOGLE);
        }

        ClientRegistration google = builder
                .clientId(authProperties.getGoogleClientId().trim())
                .clientSecret(authProperties.getGoogleClientSecret().trim())
                .scope("openid", "email", "profile")
                .redirectUri(redirectUri)
                .build();

        return new InMemoryClientRegistrationRepository(google);
    }

    /**
     * Validates that a configured OAuth base/issuer URL is non-blank and uses {@code https} (plain
     * {@code http} is permitted only for {@code localhost} and {@code 127.0.0.1}), returning the
     * normalized URL without trailing slashes.
     */
    static String requireHttpsOrLocalhost(String rawUrl, String propertyName) {
        String normalized = AuthProperties.normalizeBaseUrl(rawUrl);
        if (normalized.isEmpty()) {
            throw new IllegalStateException(
                    propertyName + " must be configured when Google sign-in is enabled");
        }
        URI uri;
        try {
            uri = URI.create(normalized);
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException(propertyName + " is not a valid URL", ex);
        }
        String scheme = uri.getScheme();
        String host = uri.getHost();
        if (scheme == null || host == null || host.isBlank() || uri.getUserInfo() != null) {
            throw new IllegalStateException(propertyName + " must be an absolute URL with a valid host");
        }
        boolean isHttps = "https".equalsIgnoreCase(scheme);
        boolean isLocalHttp = "http".equalsIgnoreCase(scheme)
                && ("localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host));
        if (!isHttps && !isLocalHttp) {
            throw new IllegalStateException(
                    propertyName + " must use https (http is allowed only for localhost or 127.0.0.1)");
        }
        return normalized;
    }

    @Bean
    @Order(1)
    public SecurityFilterChain oauth2SecurityFilterChain(
            HttpSecurity http,
            ClientRegistrationRepository clientRegistrationRepository,
            RedisAuthorizationRequestRepository authorizationRequestRepository,
            OAuthLinkIntentStore linkIntentStore,
            OAuthSuccessHandler successHandler,
            OAuthFailureHandler failureHandler,
            OAuthRedirects redirects,
            AuthRateLimiter authRateLimiter,
            ClientIpResolver clientIpResolver)
            throws Exception {
        OAuth2AuthorizationRequestResolver resolver =
                new LinkIntentAuthorizationRequestResolver(clientRegistrationRepository);
        OAuth2GuardFilter guardFilter = new OAuth2GuardFilter(
                authRateLimiter, clientIpResolver, linkIntentStore, redirects);

        return http
                .securityMatcher("/api/v1/auth/oauth2/**")
                .csrf(csrf -> csrf.disable())
                .requestCache(cache -> cache.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .securityContext(sc -> sc.securityContextRepository(new NullSecurityContextRepository()))
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                .addFilterBefore(guardFilter, OAuth2AuthorizationRequestRedirectFilter.class)
                .oauth2Login(oauth2 -> oauth2
                        .clientRegistrationRepository(clientRegistrationRepository)
                        .authorizedClientRepository(new NoOpAuthorizedClientRepository())
                        .withObjectPostProcessor(new ObjectPostProcessor<OAuth2AuthorizationRequestRedirectFilter>() {
                            @Override
                            public <O extends OAuth2AuthorizationRequestRedirectFilter> O postProcess(O filter) {
                                filter.setAuthenticationFailureHandler(failureHandler);
                                return filter;
                            }
                        })
                        .authorizationEndpoint(authorization -> authorization
                                .baseUri(AUTHORIZE_BASE_URI)
                                .authorizationRequestResolver(resolver)
                                .authorizationRequestRepository(authorizationRequestRepository))
                        .redirectionEndpoint(redirection -> redirection
                                .baseUri(CALLBACK_BASE_URI))
                        .tokenEndpoint(token -> token
                                .accessTokenResponseClient(tokenResponseClient()))
                        .successHandler(successHandler)
                        .failureHandler(failureHandler))
                .build();
    }

    /**
     * Explicit JDK-backed token client with bounded timeouts and no redirects: Spring Security's
     * default {@code RestClient.builder()} ignores {@code spring.http.clients.*} and would
     * otherwise pick up Apache HttpClient 5's automatic 429/503 {@code Retry-After} sleep.
     */
    private static RestClientAuthorizationCodeTokenResponseClient tokenResponseClient() {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofSeconds(10));

        RestClient restClient = RestClient.builder()
                .requestFactory(requestFactory)
                .configureMessageConverters(converters -> {
                    converters.addCustomConverter(new FormHttpMessageConverter());
                    converters.addCustomConverter(new OAuth2AccessTokenResponseHttpMessageConverter());
                })
                .defaultStatusHandler(new OAuth2ErrorResponseErrorHandler())
                .build();

        RestClientAuthorizationCodeTokenResponseClient client =
                new RestClientAuthorizationCodeTokenResponseClient();
        client.setRestClient(restClient);
        return client;
    }

    /**
     * Wraps Spring Security's default resolver to enable PKCE (S256) and propagate a link user id
     * verified by {@link OAuth2GuardFilter} (along with {@code prompt=select_account consent}) into
     * the saved authorization request. Plain sign-in requests never receive a link user id.
     */
    private static final class LinkIntentAuthorizationRequestResolver
            implements OAuth2AuthorizationRequestResolver {
        private final DefaultOAuth2AuthorizationRequestResolver delegate;

        LinkIntentAuthorizationRequestResolver(ClientRegistrationRepository registrations) {
            this.delegate = new DefaultOAuth2AuthorizationRequestResolver(registrations, AUTHORIZE_BASE_URI);
            this.delegate.setAuthorizationRequestCustomizer(OAuth2AuthorizationRequestCustomizers.withPkce());
        }

        @Override
        public OAuth2AuthorizationRequest resolve(HttpServletRequest request) {
            return attachLinkIntent(delegate.resolve(request), request);
        }

        @Override
        public OAuth2AuthorizationRequest resolve(HttpServletRequest request, String clientRegistrationId) {
            return attachLinkIntent(delegate.resolve(request, clientRegistrationId), request);
        }

        private OAuth2AuthorizationRequest attachLinkIntent(
                OAuth2AuthorizationRequest authRequest, HttpServletRequest request) {
            if (authRequest == null) {
                return null;
            }
            Object linkAttr = request.getAttribute(RESOLVED_LINK_INTENT_ATTR);
            if (!(linkAttr instanceof OAuthLinkIntentStore.LinkIntent intent)) {
                return authRequest;
            }
            return OAuth2AuthorizationRequest.from(authRequest)
                    .additionalParameters(params -> params.put("prompt", "select_account consent"))
                    .attributes(attrs -> {
                        attrs.put(RedisAuthorizationRequestRepository.LINK_USER_ID_ATTRIBUTE, intent.userId());
                        attrs.put(RedisAuthorizationRequestRepository.LINK_EPOCH_ATTRIBUTE, intent.epoch());
                    })
                    .build();
        }
    }

    /**
     * Enforces per-IP rate limiting on {@code /api/v1/auth/oauth2/authorize/{registrationId}} using
     * the same {@link PathPatternRequestMatcher} as Spring Security's resolver (so percent-encoded
     * paths such as {@code %61uthorize} cannot bypass it), validates/consumes the HttpOnly
     * {@code fl_oauth_link} cookie on {@code mode=link} requests (clearing the cookie and rejecting
     * missing/invalid intents before any OAuth flow starts), and converts authorize-phase
     * {@link OAuthRedirectException}s into clean {@code 302} redirects.
     */
    private static final class OAuth2GuardFilter extends OncePerRequestFilter {
        private final AuthRateLimiter rateLimiter;
        private final ClientIpResolver clientIpResolver;
        private final OAuthLinkIntentStore linkIntentStore;
        private final OAuthRedirects redirects;

        OAuth2GuardFilter(
                AuthRateLimiter rateLimiter,
                ClientIpResolver clientIpResolver,
                OAuthLinkIntentStore linkIntentStore,
                OAuthRedirects redirects) {
            this.rateLimiter = rateLimiter;
            this.clientIpResolver = clientIpResolver;
            this.linkIntentStore = linkIntentStore;
            this.redirects = redirects;
        }

        @Override
        protected void doFilterInternal(
                HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
                throws ServletException, IOException {
            if (AUTHORIZE_MATCHER.matches(request)) {
                try {
                    rateLimiter.checkOAuthAuthorizeIp(clientIpResolver.resolve(request));
                } catch (RateLimitExceededException ex) {
                    redirects.error(response, OAuthErrorCodes.RATE_LIMITED);
                    return;
                }
                if (LINK_MODE.equals(request.getParameter(MODE_PARAM))) {
                    String rawIntent = OAuthLinkIntentStore.readCookie(request);
                    response.addHeader(HttpHeaders.SET_COOKIE, linkIntentStore.clearCookie());
                    try {
                        Optional<OAuthLinkIntentStore.LinkIntent> intent = linkIntentStore.consume(rawIntent);
                        if (intent.isEmpty()) {
                            redirects.error(response, OAuthErrorCodes.OAUTH_FAILED);
                            return;
                        }
                        request.setAttribute(RESOLVED_LINK_INTENT_ATTR, intent.get());
                    } catch (OAuthRedirectException ex) {
                        redirects.error(response, ex.getErrorCode());
                        return;
                    }
                }
            }
            try {
                filterChain.doFilter(request, response);
            } catch (Throwable ex) {
                OAuthRedirectException redirect = findRedirectException(ex);
                if (redirect != null) {
                    redirects.error(response, redirect.getErrorCode());
                    return;
                }
                throw ex;
            }
        }

        private static OAuthRedirectException findRedirectException(Throwable ex) {
            for (Throwable current = ex; current != null; current = current.getCause()) {
                if (current instanceof OAuthRedirectException redirect) {
                    return redirect;
                }
            }
            return null;
        }
    }

    /**
     * No-op {@link OAuth2AuthorizedClientRepository} so Spring Security never creates an
     * {@code HttpSession} to store Google's access token after OIDC authentication completes.
     */
    private static final class NoOpAuthorizedClientRepository implements OAuth2AuthorizedClientRepository {
        @Override
        public <T extends OAuth2AuthorizedClient> T loadAuthorizedClient(
                String clientRegistrationId, Authentication principal, HttpServletRequest request) {
            return null;
        }

        @Override
        public void saveAuthorizedClient(
                OAuth2AuthorizedClient authorizedClient,
                Authentication principal,
                HttpServletRequest request,
                HttpServletResponse response) {
            // Intentionally stateless: we only consume the OIDC ID token during callback.
        }

        @Override
        public void removeAuthorizedClient(
                String clientRegistrationId,
                Authentication principal,
                HttpServletRequest request,
                HttpServletResponse response) {
            // No-op.
        }
    }
}
