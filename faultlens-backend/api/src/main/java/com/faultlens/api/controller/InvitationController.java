package com.faultlens.api.controller;

import com.faultlens.api.account.ClientIpResolver;
import com.faultlens.api.dto.AuthDtos.TokenResponse;
import com.faultlens.api.dto.InvitationDtos.InvitationPreviewResponse;
import com.faultlens.api.dto.InvitationDtos.InvitationTokenRequest;
import com.faultlens.api.dto.InvitationDtos.RegisterInvitedRequest;
import com.faultlens.api.dto.WorkspaceDtos.WorkspaceResponse;
import com.faultlens.api.security.CurrentUser;
import com.faultlens.api.security.RefreshCookieFactory;
import com.faultlens.api.workspace.InvitationAcceptanceService;
import com.faultlens.common.dto.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.security.Principal;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Using an invitation link (P11 / 19). The token travels in the body only. Preview and register are
 * public ({@link com.faultlens.api.security.SecurityConfig}); all three are rate-limited per IP.
 */
@RestController
@RequestMapping("/api/v1/invitations")
@RequiredArgsConstructor
public class InvitationController {
    private final InvitationAcceptanceService service;
    private final ClientIpResolver clientIpResolver;
    private final RefreshCookieFactory refreshCookies;

    /** Shows which workspace the link is for and whether the invited address has an account already. */
    @PostMapping("/preview")
    public ResponseEntity<ApiResponse<InvitationPreviewResponse>> preview(
            @Valid @RequestBody InvitationTokenRequest request, HttpServletRequest httpRequest) {
        return ResponseEntity.ok(ApiResponse.ok(service.preview(request.token(), clientIpResolver.resolve(httpRequest))));
    }

    /** The signed-in account, whose verified address must be the invited one, joins the workspace. */
    @PostMapping("/accept")
    public ResponseEntity<ApiResponse<WorkspaceResponse>> accept(
            @Valid @RequestBody InvitationTokenRequest request, Principal principal, HttpServletRequest httpRequest) {
        return ResponseEntity.ok(ApiResponse.ok(service.accept(
                CurrentUser.require(principal).id(), request.token(), clientIpResolver.resolve(httpRequest))));
    }

    /** Makes an account for the invited address and signs it in (access JWT + HttpOnly refresh cookie). */
    @PostMapping("/register")
    public ResponseEntity<ApiResponse<TokenResponse>> register(
            @Valid @RequestBody RegisterInvitedRequest request, HttpServletRequest httpRequest) {
        return SessionResponses.signedIn(service.register(request, clientIpResolver.resolve(httpRequest)), refreshCookies);
    }
}
