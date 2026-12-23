package com.faultlens.api.oauth;

import com.faultlens.api.oauth.LinkResult.Outcome;
import com.faultlens.api.security.RefreshCookieFactory;
import com.faultlens.api.security.RefreshTokenStore;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.stereotype.Component;

/**
 * Completes a verified Google OIDC callback (P11 / 15):
 * <ul>
 *   <li>Sign-in / sign-up: resolves the account via {@link GoogleAccountLinker}, issues a
 *       single-use refresh token cookie identical to {@code /api/v1/auth/login}, and redirects
 *       {@code 302} to {@code {APP_URL}/auth/callback} ({@code ?new=1} for newly created accounts)
 *       with no tokens or codes in the URL.</li>
 *   <li>Account link flow: when the consumed authorization request carried a link user id, binds
 *       the Google identity to that account without modifying the session or setting a refresh
 *       cookie, and redirects {@code 302} to {@code {APP_URL}/account?linked=google}.</li>
 *   <li>Any non-success outcome redirects to {@code {APP_URL}/auth/callback?error=<CODE>} without
 *       setting a refresh cookie.</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OAuthSuccessHandler implements AuthenticationSuccessHandler {
    private final GoogleAccountLinker linker;
    private final RefreshTokenStore refreshTokenStore;
    private final RefreshCookieFactory refreshCookies;
    private final OAuthRedirects redirects;

    @Override
    public void onAuthenticationSuccess(
            HttpServletRequest request, HttpServletResponse response, Authentication authentication)
            throws IOException {
        try {
            if (!(authentication.getPrincipal() instanceof OidcUser oidcUser)) {
                redirects.error(response, OAuthErrorCodes.OAUTH_FAILED);
                return;
            }

            Object linkAttr = request.getAttribute(RedisAuthorizationRequestRepository.LINK_USER_ID_ATTRIBUTE);
            if (linkAttr instanceof Long linkUserId) {
                Object epochAttr = request.getAttribute(RedisAuthorizationRequestRepository.LINK_EPOCH_ATTRIBUTE);
                if (!(epochAttr instanceof Long expectedEpoch)) {
                    redirects.error(response, OAuthErrorCodes.OAUTH_FAILED);
                    return;
                }
                handleLinkCallback(response, linkUserId, expectedEpoch, oidcUser);
                return;
            }

            handleSignInCallback(response, oidcUser);
        } catch (RuntimeException ex) {
            log.error("Unexpected failure completing Google OAuth2 callback ({})", ex.getClass().getSimpleName());
            redirects.error(response, OAuthErrorCodes.OAUTH_FAILED);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private void handleLinkCallback(
            HttpServletResponse response, long linkUserId, long expectedEpoch, OidcUser oidcUser)
            throws IOException {
        LinkResult result = linker.linkToUser(linkUserId, expectedEpoch, oidcUser);
        if (result.outcome() == Outcome.LINKED) {
            redirects.accountLinked(response, UserIdentity.PROVIDER_GOOGLE);
            return;
        }
        redirects.error(response, OAuthErrorCodes.mapOutcomeError(result.outcome()));
    }

    private void handleSignInCallback(HttpServletResponse response, OidcUser oidcUser) throws IOException {
        LinkResult result = linker.resolve(oidcUser);
        if (result.outcome() != Outcome.SIGNED_IN && result.outcome() != Outcome.CREATED) {
            redirects.error(response, OAuthErrorCodes.mapOutcomeError(result.outcome()));
            return;
        }
        if (result.sessionEpoch() == null) {
            redirects.error(response, OAuthErrorCodes.OAUTH_UNAVAILABLE);
            return;
        }

        Optional<String> refreshToken = refreshTokenStore.issue(result.userId(), result.sessionEpoch());
        if (refreshToken.isEmpty()) {
            redirects.error(response, OAuthErrorCodes.OAUTH_UNAVAILABLE);
            return;
        }

        response.addHeader(HttpHeaders.SET_COOKIE, refreshCookies.issue(refreshToken.get()));
        redirects.callbackSuccess(response, result.outcome() == Outcome.CREATED);
    }
}
