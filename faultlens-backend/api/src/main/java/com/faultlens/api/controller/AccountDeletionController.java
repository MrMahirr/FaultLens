package com.faultlens.api.controller;

import com.faultlens.api.account.AccountDeletionService;
import com.faultlens.api.account.AccountDeletionService.DeleteOutcome;
import com.faultlens.api.account.ClientIpResolver;
import com.faultlens.api.dto.AuthDtos.ConfirmDeleteAccountRequest;
import com.faultlens.api.dto.AuthDtos.DeleteAccountRequest;
import com.faultlens.api.dto.AuthDtos.DeleteAccountResponse;
import com.faultlens.api.oauth.OAuthCookieFactory;
import com.faultlens.api.security.CurrentUser;
import com.faultlens.api.security.RefreshCookieFactory;
import com.faultlens.common.dto.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.security.Principal;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Self-service account deletion endpoints ({@code /api/v1/account/delete}, P11 / 17).
 */
@RestController
@RequestMapping("/api/v1/account")
@RequiredArgsConstructor
public class AccountDeletionController {
    private final AccountDeletionService deletionService;
    private final ClientIpResolver clientIpResolver;
    private final RefreshCookieFactory refreshCookies;
    private final OAuthCookieFactory oauthCookies;

    /**
     * Deletes the authenticated account immediately (204, clearing session cookies) when the
     * account has a password and the submitted password matches; for passwordless accounts, sends a
     * 30-minute confirmation link to the verified e-mail address (202).
     */
    @PostMapping("/delete")
    @Operation(operationId = "accountDelete")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(
                responseCode = "204",
                description = "Account deleted immediately (password verified)",
                content = @Content),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(
                responseCode = "202",
                description = "Deletion confirmation e-mail sent (passwordless account)")
    })
    public ResponseEntity<ApiResponse<DeleteAccountResponse>> deleteAccount(
            Principal principal,
            @Valid @RequestBody(required = false) DeleteAccountRequest request,
            HttpServletRequest httpRequest) {
        long userId = CurrentUser.require(principal).id();
        String password = request == null ? null : request.password();
        DeleteOutcome outcome = deletionService.requestDeletion(userId, password, clientIpResolver.resolve(httpRequest));
        if (outcome == DeleteOutcome.DELETED) {
            return ResponseEntity.noContent()
                    .header(HttpHeaders.SET_COOKIE, refreshCookies.clear())
                    .header(HttpHeaders.SET_COOKIE, oauthCookies.clearLink())
                    .header(HttpHeaders.SET_COOKIE, oauthCookies.clearState())
                    .build();
        }
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(ApiResponse.ok(DeleteAccountResponse.CONFIRMATION_SENT));
    }

    /**
     * Confirms and completes deletion of a passwordless account using a single-use
     * {@code ACCOUNT_DELETE} token. Public and rate-limited per IP.
     */
    @PostMapping("/delete/confirm")
    @Operation(operationId = "accountConfirmDelete")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public ResponseEntity<Void> confirmAccountDeletion(
            @Valid @RequestBody ConfirmDeleteAccountRequest request,
            HttpServletRequest httpRequest) {
        deletionService.confirmDeletion(request.token(), clientIpResolver.resolve(httpRequest));
        return ResponseEntity.noContent()
                .header(HttpHeaders.SET_COOKIE, refreshCookies.clear())
                .header(HttpHeaders.SET_COOKIE, oauthCookies.clearLink())
                .header(HttpHeaders.SET_COOKIE, oauthCookies.clearState())
                .build();
    }
}
