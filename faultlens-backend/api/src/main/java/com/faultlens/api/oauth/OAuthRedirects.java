package com.faultlens.api.oauth;

import com.faultlens.api.account.AuthProperties;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;

/**
 * Single redirect builder and writer for Google OAuth2 callbacks and guard errors (P11 / 15).
 *
 * <p>All redirect URLs are derived solely from configured {@code faultlens.notifications.app-url},
 * never from incoming request parameters or headers.
 */
@Component
public class OAuthRedirects {
    private static final String DEFAULT_APP_URL = "http://localhost:3000";

    private final String appUrl;

    public OAuthRedirects(
            @Value("${faultlens.notifications.app-url:" + DEFAULT_APP_URL + "}") String appUrl) {
        String normalized = AuthProperties.normalizeBaseUrl(appUrl);
        this.appUrl = normalized.isEmpty() ? DEFAULT_APP_URL : normalized;
    }

    public void error(HttpServletResponse response, String errorCode) throws IOException {
        sendRedirect(response, appUrl + "/auth/callback?error=" + errorCode);
    }

    public void callbackSuccess(HttpServletResponse response, boolean created) throws IOException {
        String base = appUrl + "/auth/callback";
        sendRedirect(response, created ? base + "?new=1" : base);
    }

    public void accountLinked(HttpServletResponse response, String provider) throws IOException {
        sendRedirect(response, appUrl + "/account?linked=" + provider);
    }

    private static void sendRedirect(HttpServletResponse response, String location) throws IOException {
        response.setStatus(HttpServletResponse.SC_FOUND);
        response.setHeader(HttpHeaders.LOCATION, location);
        response.flushBuffer();
    }
}
