package com.faultlens.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.faultlens.api.account.AuthProperties;
import com.faultlens.api.account.AuthTokenService;
import com.faultlens.api.account.AuthTokenService.TokenType;
import com.faultlens.api.account.IdentifierResolver;
import com.faultlens.api.account.PendingAccountPolicy;
import com.faultlens.api.dto.AuthDtos.ChangePasswordRequest;
import com.faultlens.api.dto.AuthDtos.LoginRequest;
import com.faultlens.api.dto.AuthDtos.UpdateProfileRequest;
import com.faultlens.api.exception.ServiceUnavailableException;
import com.faultlens.api.mail.AccountMailer;
import com.faultlens.api.model.UserAccount;
import com.faultlens.api.repository.UserAccountRepository;
import com.faultlens.api.security.JwtService;
import com.faultlens.api.security.LoginAttemptLimiter;
import com.faultlens.api.security.LoginLockedException;
import com.faultlens.api.security.RefreshTokenStore;
import java.time.Duration;
import com.faultlens.common.exception.ConflictException;
import com.faultlens.common.exception.FaultLensException;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

class AuthServiceTest {
    private static final String SECRET = "faultlens-test-secret-needs-at-least-256-bits-value";

    private final RefreshTokenStore refreshTokens = mock(RefreshTokenStore.class);
    private final LoginAttemptLimiter loginLimiter = mock(LoginAttemptLimiter.class);
    private final AuthTokenService tokenService = mock(AuthTokenService.class);
    private final AccountMailer mailer = mock(AccountMailer.class);

    private AuthService authService(UserAccountRepository repository, PasswordEncoder encoder, JwtService jwt) {
        return new AuthService(repository, new IdentifierResolver(repository), encoder, jwt, refreshTokens, loginLimiter,
                new PendingAccountPolicy(new AuthProperties()), tokenService, mailer);
    }

    @Test
    void lockedUsernamesAreRejectedBeforeThePasswordIsChecked() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        UserAccount user = UserAccount.builder().id(4L).username("admin").password("hash").role("ADMIN")
                .activatedAt(Instant.now()).build();
        when(repository.findByUsernameIgnoreCase("admin")).thenReturn(Optional.of(user));
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        when(loginLimiter.isLocked(4L, "admin")).thenReturn(true);
        when(loginLimiter.lockDuration()).thenReturn(Duration.ofMinutes(15));

        assertThatThrownBy(() -> authService(repository, encoder, new JwtService(SECRET, 60_000))
                .login(new LoginRequest("admin", "right")))
                .isInstanceOf(LoginLockedException.class);
        verifyNoInteractions(encoder);
    }

    @Test
    void failuresAreCountedAndSuccessResetsTheCounterAndIssuesARefreshToken() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        UserAccount user = UserAccount.builder().id(4L).username("admin").password("hash").role("ADMIN")
                .activatedAt(Instant.now()).build();
        when(repository.findByUsernameIgnoreCase("admin")).thenReturn(Optional.of(user));
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        when(encoder.matches("right", "hash")).thenReturn(true);
        when(refreshTokens.issue(4L)).thenReturn(Optional.of("refresh-1"));
        AuthService service = authService(repository, encoder, new JwtService(SECRET, 60_000));

        assertThatThrownBy(() -> service.login(new LoginRequest("admin", "wrong")))
                .isInstanceOf(BadCredentialsException.class);
        assertThatThrownBy(() -> service.login(new LoginRequest("ghost", "wrong")))
                .isInstanceOf(BadCredentialsException.class);
        verify(loginLimiter).recordFailure(4L, "admin");
        verify(loginLimiter).recordFailure(null, "ghost");
        verify(encoder).matches(eq("wrong"), argThat(hash -> hash != null && hash.startsWith("$2a$")));

        assertThat(service.login(new LoginRequest("admin", "right")).refreshToken()).isEqualTo("refresh-1");
        verify(loginLimiter).reset(4L, "admin");
    }

    @Test
    void authenticatesByEmailAndRejectsPasswordlessAccountsThroughBcryptPath() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        UserAccount withPassword = UserAccount.builder().id(4L).username("admin")
                .email("admin@faultlens.com").password(bcrypt.encode("secret-1")).role("ADMIN")
                .activatedAt(Instant.now()).build();
        UserAccount passwordless = UserAccount.builder().id(5L).username("google-user")
                .email("google@example.com").password(null).role("VIEWER")
                .activatedAt(Instant.now()).build();
        when(repository.findByEmailIgnoreCase("ADMIN@FAULTLENS.COM")).thenReturn(Optional.of(withPassword));
        when(repository.findByEmailIgnoreCase("google@example.com")).thenReturn(Optional.of(passwordless));
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        when(encoder.matches(eq("secret-1"), eq(withPassword.getPassword()))).thenReturn(true);
        when(encoder.matches(eq("anything"), eq(AuthService.DUMMY_PASSWORD_HASH))).thenReturn(true);
        JwtService jwt = new JwtService(SECRET, 60_000);
        AuthService service = authService(repository, encoder, jwt);

        var ok = service.login(new LoginRequest("ADMIN@FAULTLENS.COM", "secret-1")).token();
        assertThat(jwt.parse(ok.token()).getSubject()).isEqualTo("4");

        // Even if the dummy hash matched, a passwordless account is still rejected with the same error.
        assertThatThrownBy(() -> service.login(new LoginRequest("google@example.com", "anything")))
                .isInstanceOf(BadCredentialsException.class)
                .hasMessage("Invalid username or password");
        verify(encoder).matches("anything", AuthService.DUMMY_PASSWORD_HASH);
        verify(loginLimiter).recordFailure(5L, "google@example.com");

        // Real BCryptPasswordEncoder accepts the dummy hash cleanly (valid cost-10 BCrypt format).
        assertThat(new BCryptPasswordEncoder().matches("not-a-real-password", AuthService.DUMMY_PASSWORD_HASH)).isFalse();
    }

    @Test
    void refreshConsumesTheTokenAndReReadsTheUser() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        // The role changed since login: the new access token carries the new role.
        UserAccount user = UserAccount.builder().id(4L).username("ayse").password("hash").role("VIEWER").build();
        when(repository.findById(4L)).thenReturn(Optional.of(user));
        when(repository.findByIdForUpdate(4L)).thenReturn(Optional.of(user));
        when(refreshTokens.consumeSession("refresh-1"))
                .thenReturn(Optional.of(new RefreshTokenStore.ConsumedSession(4L, 7L)), Optional.empty());
        when(refreshTokens.issue(4L, 7L)).thenReturn(Optional.of("refresh-2"));
        JwtService jwt = new JwtService(SECRET, 60_000);
        AuthService service = authService(repository, mock(PasswordEncoder.class), jwt);

        var session = service.refresh("refresh-1");

        assertThat(session.refreshToken()).isEqualTo("refresh-2");
        assertThat(jwt.parse(session.token().token()).get("roles", java.util.List.class)).containsExactly("VIEWER");
        assertThatThrownBy(() -> service.refresh("refresh-1")).isInstanceOf(BadCredentialsException.class);
    }

    @Test
    void authenticatesUserAndReturnsToken() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        PasswordEncoder passwordEncoder = mock(PasswordEncoder.class);
        JwtService jwtService = new JwtService(SECRET, 60_000);
        UserAccount user = UserAccount.builder().id(4L)
                .username("admin")
                .password("hash")
                .role("ADMIN")
                .activatedAt(Instant.now())
                .build();
        when(repository.findByUsernameIgnoreCase("admin")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("secret", "hash")).thenReturn(true);

        AuthService service = authService(repository, passwordEncoder, jwtService);

        var response = service.login(new LoginRequest("admin", "secret")).token();

        assertThat(jwtService.validateToken(response.token())).isTrue();
        assertThat(jwtService.parse(response.token()).getSubject()).isEqualTo("4");
        assertThat(response.expiresAt()).isNotNull();
    }

    @Test
    void rejectsInvalidPassword() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        PasswordEncoder passwordEncoder = mock(PasswordEncoder.class);
        JwtService jwtService = new JwtService(SECRET, 60_000);
        UserAccount user = UserAccount.builder()
                .username("admin")
                .password("hash")
                .role("ADMIN")
                .build();
        when(repository.findByUsernameIgnoreCase("admin")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("wrong", "hash")).thenReturn(false);

        AuthService service = authService(repository, passwordEncoder, jwtService);

        assertThatThrownBy(() -> service.login(new LoginRequest("admin", "wrong")))
                .isInstanceOf(BadCredentialsException.class);
    }

    private static final String V6_SEED_HASH = "$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy";

    private final BCryptPasswordEncoder bcrypt = new BCryptPasswordEncoder(4);

    @Test
    void seededAdminBackdoorNoLongerWorks() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        UserAccount admin = UserAccount.builder().username("admin").password(V6_SEED_HASH).role("ADMIN").build();
        when(repository.findByUsernameIgnoreCase("admin")).thenReturn(Optional.of(admin));
        AuthService service = authService(repository, bcrypt, new JwtService(SECRET, 60_000));

        assertThatThrownBy(() -> service.login(new LoginRequest("admin", "admin123")))
                .isInstanceOf(BadCredentialsException.class);
    }

    @Test
    void loginFlagsPendingPasswordChangeInResponseAndToken() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        JwtService jwtService = new JwtService(SECRET, 60_000);
        UserAccount admin = UserAccount.builder().id(4L)
                .username("admin").password(bcrypt.encode("Initial-Pass-1")).role("ADMIN")
                .activatedAt(Instant.now())
                .mustChangePassword(true).build();
        when(repository.findByUsernameIgnoreCase("admin")).thenReturn(Optional.of(admin));
        AuthService service = authService(repository, bcrypt, jwtService);

        var response = service.login(new LoginRequest("admin", "Initial-Pass-1")).token();

        assertThat(response.mustChangePassword()).isTrue();
        assertThat(JwtService.requiresPasswordChange(jwtService.parse(response.token()))).isTrue();
    }

    @Test
    void changePasswordClearsFlagAndReturnsUnrestrictedToken() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        JwtService jwtService = new JwtService(SECRET, 60_000);
        UserAccount admin = UserAccount.builder().id(4L)
                .username("admin").password(bcrypt.encode("Initial-Pass-1")).role("ADMIN")
                .activatedAt(Instant.now())
                .mustChangePassword(true).build();
        when(repository.findById(4L)).thenReturn(Optional.of(admin));
        when(repository.findByIdForUpdate(4L)).thenReturn(Optional.of(admin));
        when(repository.save(any(UserAccount.class))).thenAnswer(inv -> inv.getArgument(0));
        AuthService service = authService(repository, bcrypt, jwtService);

        var response = service.changePassword(4L, new ChangePasswordRequest("Initial-Pass-1", "Brand-New-Pass-2")).token();

        assertThat(admin.isMustChangePassword()).isFalse();
        assertThat(bcrypt.matches("Brand-New-Pass-2", admin.getPassword())).isTrue();
        assertThat(response.mustChangePassword()).isFalse();
        assertThat(JwtService.requiresPasswordChange(jwtService.parse(response.token()))).isFalse();
    }

    @Test
    void changePasswordWithWrongCurrentPasswordIsNotAnAuthFailure() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        UserAccount admin = UserAccount.builder().id(4L)
                .username("admin").password(bcrypt.encode("Initial-Pass-1")).role("ADMIN").build();
        when(repository.findById(4L)).thenReturn(Optional.of(admin));
        when(repository.findByIdForUpdate(4L)).thenReturn(Optional.of(admin));
        AuthService service = authService(repository, bcrypt, new JwtService(SECRET, 60_000));

        // 400 (FaultLensException), not 401: a 401 would log the user out in the frontend
        assertThatThrownBy(() -> service.changePassword(4L, new ChangePasswordRequest("wrong", "Brand-New-Pass-2")))
                .isInstanceOf(FaultLensException.class)
                .hasFieldOrPropertyWithValue("errorCode", "INVALID_CURRENT_PASSWORD");
    }

    @Test
    void changePasswordRejectsReusingCurrentPassword() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        UserAccount admin = UserAccount.builder().id(4L)
                .username("admin").password(bcrypt.encode("Initial-Pass-1")).role("ADMIN").build();
        when(repository.findById(4L)).thenReturn(Optional.of(admin));
        when(repository.findByIdForUpdate(4L)).thenReturn(Optional.of(admin));
        AuthService service = authService(repository, bcrypt, new JwtService(SECRET, 60_000));

        assertThatThrownBy(() -> service.changePassword(4L, new ChangePasswordRequest("Initial-Pass-1", "Initial-Pass-1")))
                .isInstanceOf(FaultLensException.class)
                .hasFieldOrPropertyWithValue("errorCode", "PASSWORD_REUSED");
    }

    // ── Profile update (P06): a rename must not leave the caller with a token for a missing user ──

    @Test
    void renameReturnsATokenForTheNewUsername() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        JwtService jwtService = new JwtService(SECRET, 60_000);
        UserAccount user = UserAccount.builder().id(4L).username("admin").email("m@example.com")
                .password("hash").role("ADMIN").activatedAt(Instant.now()).emailVerifiedAt(Instant.now()).build();
        when(repository.findById(4L)).thenReturn(Optional.of(user));
        when(repository.findByIdForUpdate(4L)).thenReturn(Optional.of(user));
        when(repository.findByUsernameIgnoreCase("mahir")).thenReturn(Optional.empty());
        when(repository.saveAndFlush(any(UserAccount.class))).thenAnswer(inv -> inv.getArgument(0));
        AuthService service = authService(repository, mock(PasswordEncoder.class), jwtService);

        var response = service.updateProfile(4L, new UpdateProfileRequest("  mahir ", "m@example.com"));

        assertThat(response.username()).isEqualTo("mahir");
        assertThat(response.email()).isEqualTo("m@example.com");
        assertThat(response.emailVerified()).isTrue();
        assertThat(jwtService.parse(response.token()).get("username", String.class)).isEqualTo("mahir");
        assertThat(response.expiresAt()).isNotNull();
    }

    @Test
    void renamingToATakenUsernameIsAConflict() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        UserAccount user = UserAccount.builder().id(4L).username("admin").password("hash").role("ADMIN")
                .activatedAt(Instant.now()).build();
        when(repository.findById(4L)).thenReturn(Optional.of(user));
        when(repository.findByIdForUpdate(4L)).thenReturn(Optional.of(user));
        UserAccount other = UserAccount.builder().username("ops").password("hash").role("ADMIN").build();
        when(repository.findByUsernameIgnoreCase("ops")).thenReturn(Optional.of(other));
        AuthService service = authService(repository, mock(PasswordEncoder.class), new JwtService(SECRET, 60_000));

        assertThatThrownBy(() -> service.updateProfile(4L, new UpdateProfileRequest("ops", null)))
                .isInstanceOf(ConflictException.class)
                .hasFieldOrPropertyWithValue("errorCode", "USERNAME_TAKEN");
    }

    @Test
    void concurrentlyTakenUsernameIsAConflictToo() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        UserAccount user = UserAccount.builder().id(4L).username("admin").password("hash").role("ADMIN")
                .activatedAt(Instant.now()).build();
        when(repository.findById(4L)).thenReturn(Optional.of(user));
        when(repository.findByIdForUpdate(4L)).thenReturn(Optional.of(user));
        when(repository.findByUsernameIgnoreCase("ops")).thenReturn(Optional.empty());
        when(repository.saveAndFlush(any(UserAccount.class)))
                .thenThrow(new DataIntegrityViolationException("users_username_key"));
        AuthService service = authService(repository, mock(PasswordEncoder.class), new JwtService(SECRET, 60_000));

        assertThatThrownBy(() -> service.updateProfile(4L, new UpdateProfileRequest("ops", null)))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void keepingTheUsernameStillReturnsAWorkingToken() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        JwtService jwtService = new JwtService(SECRET, 60_000);
        UserAccount user = UserAccount.builder().id(4L).username("admin").password(bcrypt.encode("Current-1!"))
                .role("ADMIN").activatedAt(Instant.now()).emailVerifiedAt(Instant.now()).locale("en").build();
        when(repository.findById(4L)).thenReturn(Optional.of(user));
        when(repository.findByIdForUpdate(4L)).thenReturn(Optional.of(user));
        when(repository.saveAndFlush(any(UserAccount.class))).thenAnswer(inv -> inv.getArgument(0));
        AuthService service = authService(repository, bcrypt, jwtService);

        var response = service.updateProfile(
                4L, new UpdateProfileRequest("admin", "new@example.com", "Current-1!"));

        assertThat(jwtService.parse(response.token()).getSubject()).isEqualTo("4");
        assertThat(response.email()).isEqualTo("new@example.com");
        assertThat(response.emailVerified()).isFalse();
        assertThat(user.getEmailVerifiedAt()).isNull();
        verify(tokenService).burnOpenTokens(4L, TokenType.PASSWORD_RESET, TokenType.EMAIL_CONFIRM);
    }

    @Test
    void changingEmailRequiresCurrentPasswordCountsLockoutBurnsTokensAndNotifiesOldAddress() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        JwtService jwtService = new JwtService(SECRET, 60_000);
        UserAccount user = UserAccount.builder().id(4L).username("alice").email("old@example.com")
                .password(bcrypt.encode("Right-Pass-1!")).role("VIEWER")
                .activatedAt(Instant.now()).emailVerifiedAt(Instant.now()).locale("en").build();
        when(repository.findById(4L)).thenReturn(Optional.of(user));
        when(repository.findByIdForUpdate(4L)).thenReturn(Optional.of(user));
        when(repository.saveAndFlush(any(UserAccount.class))).thenAnswer(inv -> inv.getArgument(0));
        AuthService service = authService(repository, bcrypt, jwtService);

        // Missing current password -> 400 CURRENT_PASSWORD_REQUIRED
        assertThatThrownBy(() -> service.updateProfile(4L, new UpdateProfileRequest("alice", "new@example.com")))
                .isInstanceOf(FaultLensException.class)
                .hasFieldOrPropertyWithValue("errorCode", "CURRENT_PASSWORD_REQUIRED");

        // Wrong current password -> 400 INVALID_CURRENT_PASSWORD and increments login lockout counter
        assertThatThrownBy(() -> service.updateProfile(
                4L, new UpdateProfileRequest("alice", "new@example.com", "Wrong-Pass-1!")))
                .isInstanceOf(FaultLensException.class)
                .hasFieldOrPropertyWithValue("errorCode", "INVALID_CURRENT_PASSWORD");
        verify(loginLimiter).recordFailure(4L, "alice");
        verify(mailer, never()).sendEmailChanged(any(), any(), any(), any());

        // Locked account cannot attempt email change
        when(loginLimiter.isLocked(4L, "alice")).thenReturn(true);
        when(loginLimiter.lockDuration()).thenReturn(Duration.ofMinutes(15));
        assertThatThrownBy(() -> service.updateProfile(
                4L, new UpdateProfileRequest("alice", "new@example.com", "Right-Pass-1!")))
                .isInstanceOf(LoginLockedException.class);
        when(loginLimiter.isLocked(4L, "alice")).thenReturn(false);

        // Correct password succeeds, resets verification, burns reset+confirm tokens, notifies OLD email
        var updated = service.updateProfile(
                4L, new UpdateProfileRequest("alice", "new@example.com", "Right-Pass-1!"));
        assertThat(updated.email()).isEqualTo("new@example.com");
        assertThat(updated.emailVerified()).isFalse();
        assertThat(user.getEmailVerifiedAt()).isNull();
        verify(loginLimiter).reset(4L, "alice");
        verify(tokenService).burnOpenTokens(4L, TokenType.PASSWORD_RESET, TokenType.EMAIL_CONFIRM);
        verify(mailer).sendEmailChanged("old@example.com", "alice", "n***@e***.com", "en");
    }

    @Test
    void changePasswordBurnsOpenResetTokensAndFailsClosedWhenSessionRevocationFails() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        UserAccount user = UserAccount.builder().id(4L).username("alice")
                .password(bcrypt.encode("Initial-Pass-1!")).role("VIEWER").build();
        when(repository.findById(4L)).thenReturn(Optional.of(user));
        when(repository.findByIdForUpdate(4L)).thenReturn(Optional.of(user));
        when(repository.save(any(UserAccount.class))).thenAnswer(inv -> inv.getArgument(0));
        AuthService service = authService(repository, bcrypt, new JwtService(SECRET, 60_000));

        service.changePassword(4L, new ChangePasswordRequest("Initial-Pass-1!", "Brand-New-2!"));
        verify(tokenService).burnOpenTokens(4L, TokenType.PASSWORD_RESET);
        verify(refreshTokens).revokeAllStrict(4L);

        // When Redis fails, revokeAllStrict throws 503 so @Transactional rolls back
        doThrow(new ServiceUnavailableException("Session service down", "SERVICE_UNAVAILABLE"))
                .when(refreshTokens).revokeAllStrict(4L);
        assertThatThrownBy(() -> service.changePassword(
                4L, new ChangePasswordRequest("Brand-New-2!", "Another-New-3!")))
                .isInstanceOf(ServiceUnavailableException.class)
                .hasFieldOrPropertyWithValue("errorCode", "SERVICE_UNAVAILABLE");
    }

    @Test
    void renameNormalizesToLowerCaseAndRejectsInvalidNewUsernames() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        JwtService jwtService = new JwtService(SECRET, 60_000);
        UserAccount user = UserAccount.builder().id(4L).username("admin").password("hash").role("ADMIN")
                .activatedAt(Instant.now()).build();
        when(repository.findById(4L)).thenReturn(Optional.of(user));
        when(repository.findByIdForUpdate(4L)).thenReturn(Optional.of(user));
        when(repository.saveAndFlush(any(UserAccount.class))).thenAnswer(inv -> inv.getArgument(0));
        AuthService service = authService(repository, mock(PasswordEncoder.class), jwtService);

        var response = service.updateProfile(4L, new UpdateProfileRequest("  Mahir.Dev ", null));
        assertThat(response.username()).isEqualTo("mahir.dev");

        assertThatThrownBy(() -> service.updateProfile(4L, new UpdateProfileRequest("alice@corp.com", null)))
                .isInstanceOf(FaultLensException.class)
                .hasFieldOrPropertyWithValue("errorCode", "INVALID_USERNAME");
    }

    @Test
    void legacyInvalidUsernameMayBeKeptOnProfileUpdateButCannotChangeToAnotherInvalidOne() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        JwtService jwtService = new JwtService(SECRET, 60_000);
        UserAccount legacy = UserAccount.builder().id(7L).username("alice@corp.com")
                .password(bcrypt.encode("Legacy-Pass-1!")).role("VIEWER").build();
        when(repository.findById(7L)).thenReturn(Optional.of(legacy));
        when(repository.findByIdForUpdate(7L)).thenReturn(Optional.of(legacy));
        when(repository.findByUsernameIgnoreCase("alice@corp.com")).thenReturn(Optional.of(legacy));
        when(repository.saveAndFlush(any(UserAccount.class))).thenAnswer(inv -> inv.getArgument(0));
        AuthService service = authService(repository, bcrypt, jwtService);

        // Keeping the legacy username (even setting own username as own email) is permitted and not rewritten.
        var kept = service.updateProfile(
                7L, new UpdateProfileRequest("alice@corp.com", "alice@corp.com", "Legacy-Pass-1!"));
        assertThat(kept.username()).isEqualTo("alice@corp.com");
        assertThat(kept.email()).isEqualTo("alice@corp.com");

        // Changing to another invalid username is rejected.
        assertThatThrownBy(() -> service.updateProfile(7L, new UpdateProfileRequest("other@corp.com", "alice@corp.com")))
                .isInstanceOf(FaultLensException.class)
                .hasFieldOrPropertyWithValue("errorCode", "INVALID_USERNAME");
    }

    @Test
    void profileUpdateRejectsCrossColumnEmailAndUsernameCollisions() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        UserAccount caller = UserAccount.builder().id(4L).username("bob")
                .password(bcrypt.encode("Bob-Pass-1!")).role("VIEWER").build();
        UserAccount alice = UserAccount.builder().id(5L).username("alice@corp.com").email("legacy-name")
                .password("hash").role("VIEWER").build();
        when(repository.findById(4L)).thenReturn(Optional.of(caller));
        when(repository.findByIdForUpdate(4L)).thenReturn(Optional.of(caller));
        when(repository.findByUsernameIgnoreCase("alice@corp.com")).thenReturn(Optional.of(alice));
        when(repository.findByEmailIgnoreCase("legacy-name")).thenReturn(Optional.of(alice));
        AuthService service = authService(repository, bcrypt, new JwtService(SECRET, 60_000));

        assertThatThrownBy(() -> service.updateProfile(
                4L, new UpdateProfileRequest("bob", "alice@corp.com", "Bob-Pass-1!")))
                .isInstanceOf(ConflictException.class)
                .hasFieldOrPropertyWithValue("errorCode", "EMAIL_TAKEN");

        assertThatThrownBy(() -> service.updateProfile(4L, new UpdateProfileRequest("legacy-name", null)))
                .isInstanceOf(ConflictException.class)
                .hasFieldOrPropertyWithValue("errorCode", "USERNAME_TAKEN");
    }

    @Test
    void profileUpdateClassifiesConstraintViolationsByIndexNameOnly() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        UserAccount user = UserAccount.builder().id(4L).username("admin")
                .password(bcrypt.encode("Admin-Pass-1!")).role("ADMIN")
                .activatedAt(Instant.now()).build();
        when(repository.findById(4L)).thenReturn(Optional.of(user));
        when(repository.findByIdForUpdate(4L)).thenReturn(Optional.of(user));
        AuthService service = authService(repository, bcrypt, new JwtService(SECRET, 60_000));

        // Message mentions "email" inside the username value, but the violated index is idx_users_username_lower.
        when(repository.saveAndFlush(any(UserAccount.class))).thenThrow(new DataIntegrityViolationException(
                "duplicate key value violates unique constraint \"idx_users_username_lower\" "
                        + "Detail: Key (lower(username))=(email_user) already exists."));
        assertThatThrownBy(() -> service.updateProfile(4L, new UpdateProfileRequest("email_user", null)))
                .isInstanceOf(ConflictException.class)
                .hasFieldOrPropertyWithValue("errorCode", "USERNAME_TAKEN");

        // Unrelated check constraint mentioning "email" is not disguised as EMAIL_TAKEN or USERNAME_TAKEN.
        when(repository.saveAndFlush(any(UserAccount.class))).thenThrow(new DataIntegrityViolationException(
                "new row for relation \"users\" violates check constraint \"users_email_not_blank\""));
        assertThatThrownBy(() -> service.updateProfile(
                4L, new UpdateProfileRequest("email_user", "a@example.com", "Admin-Pass-1!")))
                .isInstanceOf(DataIntegrityViolationException.class)
                .isNotInstanceOf(ConflictException.class);
    }

    @Test
    void neverActivatedAccountAlwaysGets401EvenWithTheRightPassword() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        UserAccount unverified = UserAccount.builder().id(9L).username("pending")
                .email("pending@example.test").password(bcrypt.encode("Right-Pass-1!")).role("VIEWER")
                .activatedAt(null).build();
        when(repository.findByUsernameIgnoreCase("pending")).thenReturn(Optional.of(unverified));
        AuthService service = authService(repository, bcrypt, new JwtService(SECRET, 60_000));

        // Wrong password: 401 AUTH_FAILED
        assertThatThrownBy(() -> service.login(new LoginRequest("pending", "Wrong-Pass-1!")))
                .isInstanceOf(BadCredentialsException.class);

        // Correct password: still 401, identical to an unknown account (no "not verified" oracle).
        assertThatThrownBy(() -> service.login(new LoginRequest("pending", "Right-Pass-1!")))
                .isInstanceOf(BadCredentialsException.class)
                .hasMessage("Invalid username or password");
    }

    @Test
    void pendingAccountPastItsFortyEightHoursIsTreatedAsNonExistent() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        UserAccount stale = UserAccount.builder().id(11L).username("stale")
                .email("stale@example.test").password(bcrypt.encode("Right-Pass-1!")).role("VIEWER")
                .createdAt(Instant.now().minus(Duration.ofHours(49))).activatedAt(null).build();
        when(repository.findByUsernameIgnoreCase("stale")).thenReturn(Optional.of(stale));
        AuthService service = authService(repository, bcrypt, new JwtService(SECRET, 60_000));

        assertThatThrownBy(() -> service.login(new LoginRequest("stale", "Right-Pass-1!")))
                .isInstanceOf(BadCredentialsException.class);
        // Treated as unknown: the lock counter is keyed by the identifier, not by an account id.
        verify(loginLimiter).recordFailure(null, "stale");
    }

    @Test
    void loginWithPasswordOver72BytesDoesNotThrow500() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        UserAccount active = UserAccount.builder().id(10L).username("alice")
                .password(bcrypt.encode("Right-Pass-1!")).role("VIEWER").activatedAt(Instant.now()).build();
        when(repository.findByUsernameIgnoreCase("alice")).thenReturn(Optional.of(active));
        AuthService service = authService(repository, bcrypt, new JwtService(SECRET, 60_000));

        assertThatThrownBy(() -> service.login(new LoginRequest("alice", "ş".repeat(40))))
                .isInstanceOf(BadCredentialsException.class);
    }

    @Test
    void emailPolicyRejectsUnicodeLookalikesAndCaseOnlyChangesNeedNoPasswordButAreStoredNormalized() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        UserAccount user = UserAccount.builder().id(4L).username("alice").email("victim@gmail.com")
                .password(bcrypt.encode("Right-Pass-1!")).role("VIEWER")
                .activatedAt(Instant.now()).emailVerifiedAt(Instant.now()).locale("en").build();
        when(repository.findById(4L)).thenReturn(Optional.of(user));
        when(repository.findByIdForUpdate(4L)).thenReturn(Optional.of(user));
        when(repository.saveAndFlush(any(UserAccount.class))).thenAnswer(inv -> inv.getArgument(0));
        AuthService service = authService(repository, bcrypt, new JwtService(SECRET, 60_000));

        // Dotted capital I folds to "i" in some comparisons: it must never be accepted as the same address.
        assertThatThrownBy(() -> service.updateProfile(
                4L, new UpdateProfileRequest("alice", "victim@gma\u0130l.com", "Right-Pass-1!")))
                .isInstanceOf(FaultLensException.class)
                .hasFieldOrPropertyWithValue("errorCode", "INVALID_EMAIL");
        verify(repository, never()).saveAndFlush(any(UserAccount.class));

        // Case-only edit: same address -> no password, still verified, stored lower-case, nobody notified.
        var updated = service.updateProfile(4L, new UpdateProfileRequest("alice", "  Victim@GMAIL.com "));
        assertThat(updated.email()).isEqualTo("victim@gmail.com");
        assertThat(updated.emailVerified()).isTrue();
        assertThat(user.getEmailVerifiedAt()).isNotNull();
        verify(tokenService, never()).burnOpenTokens(any(Long.class), any(TokenType[].class));
        verify(mailer, never()).sendEmailChanged(any(), any(), any(), any());
    }

    @Test
    void changePasswordWrongCurrentPasswordCountsTowardLockoutAndLockedAccountsAreRefused() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        UserAccount user = UserAccount.builder().id(4L).username("alice")
                .password(bcrypt.encode("Initial-Pass-1!")).role("VIEWER").build();
        when(repository.findById(4L)).thenReturn(Optional.of(user));
        AuthService service = authService(repository, bcrypt, new JwtService(SECRET, 60_000));

        assertThatThrownBy(() -> service.changePassword(4L, new ChangePasswordRequest("wrong", "Brand-New-2!")))
                .isInstanceOf(FaultLensException.class)
                .hasFieldOrPropertyWithValue("errorCode", "INVALID_CURRENT_PASSWORD");
        verify(loginLimiter).recordFailure(4L, "alice");

        when(loginLimiter.isLocked(4L, "alice")).thenReturn(true);
        when(loginLimiter.lockDuration()).thenReturn(Duration.ofMinutes(15));
        assertThatThrownBy(() -> service.changePassword(
                4L, new ChangePasswordRequest("Initial-Pass-1!", "Brand-New-2!")))
                .isInstanceOf(LoginLockedException.class);
        verify(refreshTokens, never()).revokeAllStrict(4L);
    }
}
