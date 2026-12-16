package com.faultlens.api.oauth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.stereotype.Component;

/**
 * Redirects failed or cancelled Google OAuth2 callbacks to
 * {@code {APP_URL}/auth/callback?error=<CODE>} without setting any refresh cookie (P11 / 15).
 * Never logs codes, states, tokens, or e-mail addresses.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OAuthFailureHandler implements AuthenticationFailureHandler {
    private final OAuthRedirects redirects;

    @Override
    public void onAuthenticationFailure(
            HttpServletRequest request, HttpServletResponse response, AuthenticationException exception)
            throws IOException {
        try {
            String code = resolveErrorCode(exception);
            log.warn("Google OAuth2 authentication failed (code={}, exception={})",
                    code, exception == null ? "none" : exception.getClass().getSimpleName());
            redirects.error(response, code);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    static String resolveErrorCode(AuthenticationException exception) {
        for (Throwable current = exception; current != null; current = current.getCause()) {
            if (current instanceof OAuthRedirectException redirect) {
                return redirect.getErrorCode();
            }
        }
        if (exception instanceof OAuth2AuthenticationException oauthEx) {
            OAuth2Error error = oauthEx.getError();
            String errorCode = error == null ? null : error.getErrorCode();
            if ("access_denied".equals(errorCode)) {
                return OAuthErrorCodes.OAUTH_CANCELLED;
            }
            if (OAuthErrorCodes.INTERNAL_UNAVAILABLE.equals(errorCode)) {
                return OAuthErrorCodes.OAUTH_UNAVAILABLE;
            }
        }
        return OAuthErrorCodes.OAUTH_FAILED;
    }
}
