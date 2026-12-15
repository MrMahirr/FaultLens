package com.faultlens.api.service;

import com.faultlens.api.account.IdentifierResolver;
import com.faultlens.api.account.UserAccountConflicts;
import com.faultlens.api.account.UsernamePolicy;
import com.faultlens.api.dto.AuthDtos.ChangePasswordRequest;
import com.faultlens.api.dto.AuthDtos.LoginRequest;
import com.faultlens.api.dto.AuthDtos.ProfileResponse;
import com.faultlens.api.dto.AuthDtos.ProfileUpdateResponse;
import com.faultlens.api.dto.AuthDtos.TokenResponse;
import com.faultlens.api.dto.AuthDtos.UpdateProfileRequest;
import com.faultlens.api.model.UserAccount;
import com.faultlens.api.repository.UserAccountRepository;
import com.faultlens.api.security.JwtService;
import com.faultlens.api.security.LoginAttemptLimiter;
import com.faultlens.api.security.LoginLockedException;
import com.faultlens.api.security.RefreshTokenStore;
import com.faultlens.common.exception.ConflictException;
import com.faultlens.common.exception.FaultLensException;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Login, token refresh and the caller's own account.
 *
 * <p>Sessions (P07): a short-lived access JWT ({@code faultlens.jwt.expiration-ms}, 15 minutes)
 * plus a single-use refresh token that the controller puts into an HttpOnly cookie. Refreshing
 * re-reads the user, so role changes and deletions take effect within one access-token lifetime.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AuthService {
    /**
     * Valid BCrypt cost-10 hash used when an identifier matches no account or a passwordless
     * (external-provider-only) account, so password verification work runs regardless and timing
     * does not distinguish unknown accounts from wrong passwords. Never accepted as a match.
     */
    static final String DUMMY_PASSWORD_HASH =
            "$2a$10$7EqJtq98hPqEX7fNZaFWoOHi6M9tN/w.0d5V0pD2X5p3V9M5mJ2uG";

    private final UserAccountRepository userRepository;
    private final IdentifierResolver identifierResolver;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final RefreshTokenStore refreshTokens;
    private final LoginAttemptLimiter loginLimiter;

    /** Response body plus the refresh token for the cookie ({@code null}: none issued). */
    public record AuthSession(TokenResponse token, String refreshToken) {
    }

    /**
     * Authenticates a user by username or e-mail. After too many failures the resolved account
     * (or unknown identifier) is locked for a while, whether or not the next password is right.
     */
    public AuthSession login(LoginRequest request) {
        String identifier = request.username();
        UserAccount user = identifierResolver.resolve(identifier).orElse(null);
        Long accountId = user == null ? null : user.getId();
        if (loginLimiter.isLocked(accountId, identifier)) {
            throw new LoginLockedException(loginLimiter.lockDuration());
        }
        String storedHash = user == null ? null : user.getPassword();
        boolean hasPassword = storedHash != null && !storedHash.isBlank();
        boolean passwordMatches = passwordEncoder.matches(
                request.password(), hasPassword ? storedHash : DUMMY_PASSWORD_HASH);
        if (!hasPassword || !passwordMatches) {
            loginLimiter.recordFailure(accountId, identifier);
            throw new BadCredentialsException("Invalid username or password");
        }
        loginLimiter.reset(accountId, identifier);
        return sessionFor(user);
    }

    /**
     * Exchanges a refresh token for a new access token and a new refresh token (rotation).
     */
    public AuthSession refresh(String refreshToken) {
        Long userId = refreshTokens.consume(refreshToken)
                .orElseThrow(() -> new BadCredentialsException("Session expired; please log in again"));
        UserAccount user = userRepository.findById(userId)
                .orElseThrow(() -> new BadCredentialsException("Session expired; please log in again"));
        return sessionFor(user);
    }

    /** Ends the session of this refresh token (idempotent). */
    public void logout(String refreshToken) {
        refreshTokens.revoke(refreshToken);
    }

    /**
     * Returns the profile of the authenticated user.
     */
    public ProfileResponse getProfile(long userId) {
        UserAccount user = findUserById(userId);
        return new ProfileResponse(user.getUsername(), user.getEmail(), user.getRole());
    }

    /**
     * Updates the profile (username, email) of the authenticated user.
     */
    @Transactional
    public ProfileUpdateResponse updateProfile(long userId, UpdateProfileRequest request) {
        UserAccount user = findUserById(userId);
        String rawUsername = request.username().trim();
        // Existing legacy usernames may not match A5; keep them untouched when unchanged, but enforce
        // A5 + lower-case normalization on any rename.
        String newUsername = rawUsername.equals(user.getUsername())
                ? user.getUsername()
                : UsernamePolicy.normalizeAndValidate(rawUsername);
        String newEmail = blankToNull(request.email());
        if (!newUsername.equalsIgnoreCase(user.getUsername())
                && (isOtherUser(userRepository.findByUsernameIgnoreCase(newUsername), userId)
                        || isOtherUser(userRepository.findByEmailIgnoreCase(newUsername), userId))) {
            throw new ConflictException("Username is already taken", "USERNAME_TAKEN");
        }
        if (newEmail != null && (user.getEmail() == null || !newEmail.equalsIgnoreCase(user.getEmail()))
                && (isOtherUser(userRepository.findByEmailIgnoreCase(newEmail), userId)
                        || isOtherUser(userRepository.findByUsernameIgnoreCase(newEmail), userId))) {
            throw new ConflictException("Email is already in use", "EMAIL_TAKEN");
        }
        user.setUsername(newUsername);
        user.setEmail(newEmail);
        UserAccount saved;
        try {
            saved = userRepository.saveAndFlush(user);
        } catch (DataIntegrityViolationException ex) {
            ConflictException conflict = UserAccountConflicts.toConflict(ex).orElse(null);
            if (conflict != null) {
                throw conflict;
            }
            throw ex;
        }
        TokenResponse token = accessTokenFor(saved);
        return new ProfileUpdateResponse(saved.getUsername(), saved.getEmail(), saved.getRole(),
                token.token(), token.expiresAt());
    }

    /**
     * Changes the password of the authenticated user, clears the password-change requirement and
     * ends every other session (a fresh refresh token is issued for this one).
     *
     * <p>A wrong current password is reported as 400 (not 401): the caller is authenticated, and a
     * 401 would make the frontend log the user out.
     */
    @Transactional
    public AuthSession changePassword(long userId, ChangePasswordRequest request) {
        UserAccount user = findUserById(userId);
        if (user.getPassword() == null || !passwordEncoder.matches(request.currentPassword(), user.getPassword())) {
            throw new FaultLensException("Current password is incorrect", "INVALID_CURRENT_PASSWORD");
        }
        if (request.newPassword().equals(request.currentPassword())) {
            throw new FaultLensException("New password must differ from the current password", "PASSWORD_REUSED");
        }
        user.setPassword(passwordEncoder.encode(request.newPassword()));
        user.setMustChangePassword(false);
        UserAccount saved = userRepository.save(user);
        if (saved.getId() != null) {
            refreshTokens.revokeAll(saved.getId());
        }
        return sessionFor(saved);
    }

    private static boolean isOtherUser(Optional<UserAccount> match, long userId) {
        return match.isPresent() && !Long.valueOf(userId).equals(match.get().getId());
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private UserAccount findUserById(long userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> new BadCredentialsException("User not found"));
    }

    private AuthSession sessionFor(UserAccount user) {
        String refresh = user.getId() == null ? null : refreshTokens.issue(user.getId()).orElse(null);
        return new AuthSession(accessTokenFor(user), refresh);
    }

    private TokenResponse accessTokenFor(UserAccount user) {
        String token = jwtService.generateToken(
                user.getId(), user.getUsername(), List.of(user.getRole()), user.isMustChangePassword());
        return new TokenResponse(token, jwtService.expiresAt(), user.isMustChangePassword());
    }
}
