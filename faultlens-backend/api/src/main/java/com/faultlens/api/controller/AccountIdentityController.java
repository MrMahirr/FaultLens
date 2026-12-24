package com.faultlens.api.controller;

import com.faultlens.api.dto.AccountIdentityDtos.AccountIdentitiesResponse;
import com.faultlens.api.dto.AccountIdentityDtos.LinkGoogleRequest;
import com.faultlens.api.dto.AccountIdentityDtos.LinkGoogleResponse;
import com.faultlens.api.oauth.AccountIdentityService;
import com.faultlens.api.oauth.AccountIdentityService.LinkStart;
import com.faultlens.api.security.CurrentUser;
import com.faultlens.common.dto.ApiResponse;
import jakarta.validation.Valid;
import java.security.Principal;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Authenticated account external-identity management endpoints ({@code /api/v1/account/identities},
 * P11 / 15). Requires a user bearer JWT and operates outside any project scope.
 */
@RestController
@RequestMapping("/api/v1/account/identities")
@RequiredArgsConstructor
public class AccountIdentityController {
    private final AccountIdentityService identityService;

    /** Lists linked external identities and whether the account currently has a local password. */
    @GetMapping
    public ResponseEntity<ApiResponse<AccountIdentitiesResponse>> list(Principal principal) {
        long userId = CurrentUser.require(principal).id();
        return ResponseEntity.ok(ApiResponse.ok(identityService.listIdentities(userId)));
    }

    /**
     * Confirms current password, sets the HttpOnly {@code fl_oauth_link} cookie binding the
     * single-use link intent to this browser, and returns the Google OAuth2 authorize URL.
     */
    @PostMapping("/google")
    public ResponseEntity<ApiResponse<LinkGoogleResponse>> startGoogleLink(
            Principal principal, @Valid @RequestBody LinkGoogleRequest request) {
        long userId = CurrentUser.require(principal).id();
        LinkStart start = identityService.startGoogleLink(userId, request.password());
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, start.linkCookie())
                .body(ApiResponse.ok(start.response()));
    }

    /** Unlinks the Google identity from the authenticated account (requires an existing password). */
    @DeleteMapping("/google")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public ResponseEntity<Void> unlinkGoogle(Principal principal) {
        long userId = CurrentUser.require(principal).id();
        identityService.unlinkGoogle(userId);
        return ResponseEntity.noContent().build();
    }
}
