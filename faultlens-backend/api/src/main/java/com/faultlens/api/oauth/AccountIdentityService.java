package com.faultlens.api.oauth;

import com.faultlens.api.account.AuthProperties;
import com.faultlens.api.dto.AccountIdentityDtos.AccountIdentitiesResponse;
import com.faultlens.api.dto.AccountIdentityDtos.LinkGoogleResponse;
import com.faultlens.api.dto.AccountIdentityDtos.LinkedIdentityDto;
import com.faultlens.api.exception.ServiceUnavailableException;
import com.faultlens.api.exception.UnauthorizedException;
import com.faultlens.api.model.UserAccount;
import com.faultlens.api.repository.UserAccountRepository;
import com.faultlens.api.service.AuthService;
import com.faultlens.common.exception.ConflictException;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Self-service external identity listing, Google account linking initiation, and unlinking for
 * authenticated accounts (P11 / 15).
 */
@Service
@RequiredArgsConstructor
public class AccountIdentityService {
    private final UserAccountRepository userRepository;
    private final UserIdentityRepository identityRepository;
    private final AuthService authService;
    private final AuthProperties authProperties;
    private final OAuthLinkIntentStore linkIntentStore;

    /** Result of initiating a link flow: public authorize URL plus the HttpOnly link cookie. */
    public record LinkStart(LinkGoogleResponse response, String linkCookie) {
    }

    @Transactional(readOnly = true)
    public AccountIdentitiesResponse listIdentities(long userId) {
        UserAccount user = userRepository.findById(userId)
                .filter(account -> !account.isDeleted())
                .orElseThrow(() -> new BadCredentialsException("User not found"));
        List<LinkedIdentityDto> identities = identityRepository.findAllByUserIdOrderByCreatedAtAsc(userId).stream()
                .map(id -> new LinkedIdentityDto(id.getProvider(), id.getEmail(), id.getCreatedAt()))
                .toList();
        boolean hasPassword = user.getPassword() != null && !user.getPassword().isBlank();
        return new AccountIdentitiesResponse(identities, hasPassword);
    }

    /**
     * Verifies the caller's current password outside any DB transaction (so BCrypt CPU time never
     * holds a DB connection), creates a single-use cookie-bound Redis link intent, and returns the
     * plain authorize URL ({@code ?mode=link}) along with the {@code fl_oauth_link} Set-Cookie value.
     */
    public LinkStart startGoogleLink(long userId, String password) {
        if (!authProperties.isGoogleEnabled()) {
            throw new ServiceUnavailableException("Google sign-in is not enabled", "GOOGLE_DISABLED");
        }
        UserAccount user = userRepository.findById(userId)
                .filter(account -> !account.isDeleted())
                .orElseThrow(() -> new BadCredentialsException("User not found"));
        if (user.getManagedByWorkspaceId() != null) {
            throw new ConflictException(
                    "Workspace-managed accounts cannot link external identities", "ACCOUNT_MANAGED");
        }
        if (identityRepository.findByUserIdAndProvider(userId, UserIdentity.PROVIDER_GOOGLE).isPresent()) {
            throw new ConflictException("Google account is already linked", "IDENTITY_ALREADY_LINKED");
        }
        if (!authService.verifyCurrentPassword(user, password)) {
            throw new UnauthorizedException("Invalid credentials", "INVALID_CREDENTIALS");
        }
        String intent = linkIntentStore.create(userId);
        String linkCookie = linkIntentStore.buildCookie(intent);
        String authorizeUrl = authProperties.normalizedApiPublicUrl()
                + GoogleLoginConfig.AUTHORIZE_BASE_URI + "/" + UserIdentity.PROVIDER_GOOGLE
                + "?mode=" + GoogleLoginConfig.LINK_MODE;
        return new LinkStart(new LinkGoogleResponse(authorizeUrl), linkCookie);
    }

    @Transactional
    public void unlinkGoogle(long userId) {
        UserAccount user = userRepository.findByIdForUpdate(userId)
                .filter(account -> !account.isDeleted())
                .orElseThrow(() -> new BadCredentialsException("User not found"));
        boolean hasPassword = user.getPassword() != null && !user.getPassword().isBlank();
        if (!hasPassword) {
            throw new ConflictException(
                    "A password must be set before unlinking Google", "PASSWORD_REQUIRED");
        }
        identityRepository.deleteByUserIdAndProvider(userId, UserIdentity.PROVIDER_GOOGLE);
    }
}
