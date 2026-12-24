package com.faultlens.api.controller;

import com.faultlens.api.dto.AuthDtos.TokenResponse;
import com.faultlens.api.security.RefreshCookieFactory;
import com.faultlens.api.service.AuthService.AuthSession;
import com.faultlens.common.dto.ApiResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

/** The answer of every endpoint that signs somebody in: the access token, and the refresh token as a cookie. */
final class SessionResponses {
    private SessionResponses() {
    }

    static ResponseEntity<ApiResponse<TokenResponse>> signedIn(AuthSession session, RefreshCookieFactory refreshCookies) {
        ResponseEntity.BodyBuilder response = ResponseEntity.ok();
        if (session.refreshToken() != null) {
            response.header(HttpHeaders.SET_COOKIE, refreshCookies.issue(session.refreshToken()));
        }
        return response.body(ApiResponse.ok(session.token()));
    }
}
