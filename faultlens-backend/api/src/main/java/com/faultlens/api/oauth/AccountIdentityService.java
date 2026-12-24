package com.faultlens.api.oauth;

import com.faultlens.api.account.AccountPasswordLock;
import com.faultlens.api.account.AuthProperties;
import com.faultlens.api.dto.AccountIdentityDtos.AccountIdentitiesResponse;
import com.faultlens.api.dto.AccountIdentityDtos.LinkGoogleResponse;
import com.faultlens.api.dto.AccountIdentityDtos.LinkedIdentityDto;
import com.faultlens.api.exception.ServiceUnavailableException;
import com.faultlens.api.exception.UnauthorizedException;
import com.faultlens.api.model.UserAccount;
import com.faultlens.api.repository.UserAccountRepository;
import com.faultlens.api.security.RefreshTokenStore;
import com.faultlens.api.service.AuthService;
import com.faultlens.common.exception.ConflictException;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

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
    private final AccountPasswordLock passwordLock;
    private final RefreshTokenStore refreshTokens;
    private final TransactionTemplate transaction;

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
     * holds a DB connection), then opens a short transaction that locks the user row, re-verifies
     * the password hash directly from PostgreSQL, checks the account is live, activated and
     * unmanaged, and reads the session epoch under that lock before creating a single-use
     * cookie-bound Redis link intent. Returns the plain authorize URL ({@code ?mode=link}) along
     * with the {@code fl_oauth_link} Set-Cookie value.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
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
        String verifiedHash = user.getPassword();
        if (!authService.verifyCurrentPassword(user, password)) {
            throw new UnauthorizedException("Invalid credentials", "INVALID_CREDENTIALS");
        }
        long epoch = Objects.requireNonNull(transaction.execute(status -> {
            AccountPasswordLock.CheckResult checked = passwordLock.lockAndVerifyHash(userId, verifiedHash);
            if (checked.isMissingOrDeleted()) {
                throw new BadCredentialsException("User not found");
            }
            if (!checked.matched() || checked.user().getActivatedAt() == null) {
                throw new UnauthorizedException("Invalid credentials", "INVALID_CREDENTIALS");
            }
            if (checked.user().getManagedByWorkspaceId() != null) {
                throw new ConflictException(
                        "Workspace-managed accounts cannot link external identities", "ACCOUNT_MANAGED");
            }
            if (identityRepository.findByUserIdAndProvider(userId, UserIdentity.PROVIDER_GOOGLE).isPresent()) {
                throw new ConflictException("Google account is already linked", "IDENTITY_ALREADY_LINKED");
            }
            return refreshTokens.readEpoch(userId).orElseThrow(() -> new ServiceUnavailableException(
                    "OAuth account linking is temporarily unavailable; please try again",
                    OAuthErrorCodes.OAUTH_UNAVAILABLE));
        }));
        String intent = linkIntentStore.create(userId, epoch);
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
