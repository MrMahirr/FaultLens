package com.faultlens.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.faultlens.api.account.AccountPasswordLock;
import com.faultlens.api.account.AccountRecovery;
import com.faultlens.api.account.AuthProperties;
import com.faultlens.api.account.AuthRateLimiter;
import com.faultlens.api.account.AuthTokenService;
import com.faultlens.api.account.AuthTokenService.TokenType;
import com.faultlens.api.account.EmailChangeService;
import com.faultlens.api.account.IdentifierResolver;
import com.faultlens.api.account.IdentityHasher;
import com.faultlens.api.account.PendingAccountCleaner;
import com.faultlens.api.account.PendingAccountPolicy;
import com.faultlens.api.account.PendingEmailChange;
import com.faultlens.api.account.UsernameReservationStore;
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
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Duration;
import com.faultlens.common.exception.ConflictException;
import com.faultlens.common.exception.FaultLensException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class AuthServiceTest {
    private static final String SECRET = "faultlens-test-secret-needs-at-least-256-bits-value";

    private final RefreshTokenStore refreshTokens = mock(RefreshTokenStore.class);
    private final LoginAttemptLimiter loginLimiter = mock(LoginAttemptLimiter.class);
    private final AuthTokenService tokenService = mock(AuthTokenService.class);
    private final IdentityHasher identityHasher = new IdentityHasher("test-pepper", SECRET, new org.springframework.mock.env.MockEnvironment());
    private final AccountMailer mailer = mock(AccountMailer.class);
    private final AuthRateLimiter rateLimiter = mock(AuthRateLimiter.class);
    private final AccountRecovery accountRecovery = mock(AccountRecovery.class);
    private final UsernameReservationStore usernameReservations = mock(UsernameReservationStore.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final TransactionTemplate transaction = immediateTransaction();
    private final EmailChangeService emailChangeService = new EmailChangeService(
            new AuthProperties(), tokenService, rateLimiter, identityHasher, mailer,
            mock(PendingEmailChange.class), mock(PendingAccountCleaner.class), jdbc, transaction);
    private static final String CLIENT_IP = "203.0.113.9";

    private static TransactionTemplate immediateTransaction() {
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any(TransactionDefinition.class))).thenAnswer(inv -> new SimpleTransactionStatus());
        return new TransactionTemplate(txManager);
    }

    @SuppressWarnings("unchecked")
    private void stubFreshUser(UserAccount user) {
        when(jdbc.query(contains("FOR NO KEY UPDATE"), any(RowMapper.class), eq(user.getId())))
                .thenAnswer(inv -> {
                    RowMapper<?> mapper = inv.getArgument(1);
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getLong("id")).thenReturn(user.getId());
                    when(rs.getString("username")).thenReturn(user.getUsername());
                    when(rs.getString("role")).thenReturn(user.getRole());
                    when(rs.getString("password")).thenReturn(user.getPassword());
                    when(rs.getBoolean("must_change_password")).thenReturn(user.isMustChangePassword());
                    when(rs.getTimestamp("activated_at")).thenReturn(
                            user.getActivatedAt() == null ? null : Timestamp.from(user.getActivatedAt()));
                    when(rs.getTimestamp("deleted_at")).thenReturn(
                            user.getDeletedAt() == null ? null : Timestamp.from(user.getDeletedAt()));
                    return List.of(mapper.mapRow(rs, 0));
                });
    }

    private AuthService authService(UserAccountRepository repository, PasswordEncoder encoder, JwtService jwt) {
        return new AuthService(repository, new IdentifierResolver(repository), encoder, jwt, refreshTokens, loginLimiter,
                new PendingAccountPolicy(new AuthProperties()), tokenService, rateLimiter, accountRecovery,
                emailChangeService, usernameReservations, new AccountPasswordLock(jdbc), transaction);
    }

    @Test
    void lockedUsernamesAreRejectedBeforeThePasswordIsChecked() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        UserAccount user = UserAccount.builder().id(4L).username("admin").password("hash").role("ADMIN")
                .activatedAt(Instant.now()).build();
        when(repository.findByUsernameIgnoreCase("admin")).thenReturn(Optional.of(user));
        stubFreshUser(user);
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
        stubFreshUser(user);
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
        stubFreshUser(withPassword);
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
        stubFreshUser(user);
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
        stubFreshUser(admin);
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
        when(repository.saveAndFlush(any(UserAccount.class))).thenAnswer(inv -> inv.getArgument(0));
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

        var response = service.updateProfile(4L, new UpdateProfileRequest("  mahir ", "m@example.com"), CLIENT_IP);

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

        assertThatThrownBy(() -> service.updateProfile(4L, new UpdateProfileRequest("ops", null), CLIENT_IP))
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

        assertThatThrownBy(() -> service.updateProfile(4L, new UpdateProfileRequest("ops", null), CLIENT_IP))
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
        when(tokenService.issue(eq(4L), eq(TokenType.EMAIL_CHANGE), eq(null), any())).thenReturn("change-tok-1");
        AuthService service = authService(repository, bcrypt, jwtService);

        var response = service.updateProfile(
                4L, new UpdateProfileRequest("admin", "new@example.com", "Current-1!"), CLIENT_IP);

        assertThat(jwtService.parse(response.token()).getSubject()).isEqualTo("4");
        assertThat(response.email()).isNull();
        assertThat(response.emailPending()).isEqualTo("new@example.com");
        assertThat(response.emailVerified()).isTrue();
        assertThat(user.getEmailVerifiedAt()).isNotNull();
        verify(tokenService).issue(eq(4L), eq(TokenType.EMAIL_CHANGE), eq(null), eq(identityHasher.pseudonym("new@example.com")));
        verify(mailer).sendEmailChange("new@example.com", "admin", "change-tok-1", "en");
    }

    @Test
    void changingEmailRequiresCurrentPasswordCountsLockoutStoresPendingAndNotifiesBothAddresses() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        JwtService jwtService = new JwtService(SECRET, 60_000);
        UserAccount user = UserAccount.builder().id(4L).username("alice").email("old@example.com")
                .password(bcrypt.encode("Right-Pass-1!")).role("VIEWER")
                .activatedAt(Instant.now()).emailVerifiedAt(Instant.now()).locale("en").build();
        when(repository.findById(4L)).thenReturn(Optional.of(user));
        when(repository.findByIdForUpdate(4L)).thenReturn(Optional.of(user));
        when(repository.saveAndFlush(any(UserAccount.class))).thenAnswer(inv -> inv.getArgument(0));
        when(tokenService.issue(eq(4L), eq(TokenType.EMAIL_CHANGE), eq(null), any())).thenReturn("change-tok-2");
        when(tokenService.issue(eq(4L), eq(TokenType.EMAIL_CHANGE_CANCEL), eq(null), any())).thenReturn("cancel-tok-2");
        AuthService service = authService(repository, bcrypt, jwtService);

        // Missing current password -> 400 CURRENT_PASSWORD_REQUIRED
        assertThatThrownBy(() -> service.updateProfile(4L, new UpdateProfileRequest("alice", "new@example.com"), CLIENT_IP))
                .isInstanceOf(FaultLensException.class)
                .hasFieldOrPropertyWithValue("errorCode", "CURRENT_PASSWORD_REQUIRED");

        // Wrong current password -> 400 INVALID_CURRENT_PASSWORD and increments login lockout counter
        assertThatThrownBy(() -> service.updateProfile(
                4L, new UpdateProfileRequest("alice", "new@example.com", "Wrong-Pass-1!"), CLIENT_IP))
                .isInstanceOf(FaultLensException.class)
                .hasFieldOrPropertyWithValue("errorCode", "INVALID_CURRENT_PASSWORD");
        verify(loginLimiter).recordFailure(4L, "alice");
        verify(mailer, never()).sendEmailChange(any(), any(), any(), any());
        verify(mailer, never()).sendEmailChangeRequested(any(), any(), any(), any(), any());

        // Locked account cannot attempt email change
        when(loginLimiter.isLocked(4L, "alice")).thenReturn(true);
        when(loginLimiter.lockDuration()).thenReturn(Duration.ofMinutes(15));
        assertThatThrownBy(() -> service.updateProfile(
                4L, new UpdateProfileRequest("alice", "new@example.com", "Right-Pass-1!"), CLIENT_IP))
                .isInstanceOf(LoginLockedException.class);
        when(loginLimiter.isLocked(4L, "alice")).thenReturn(false);

        // Correct password stores pending_email, keeps current email + verified status, sends confirmation + old notice
        var updated = service.updateProfile(
                4L, new UpdateProfileRequest("alice", "new@example.com", "Right-Pass-1!"), CLIENT_IP);
        assertThat(updated.email()).isEqualTo("old@example.com");
        assertThat(updated.emailPending()).isEqualTo("new@example.com");
        assertThat(updated.emailVerified()).isTrue();
        assertThat(user.getEmailVerifiedAt()).isNotNull();
        verify(loginLimiter).reset(4L, "alice");
        verify(tokenService, never()).burnOpenTokens(any(Long.class), any(TokenType[].class));
        verify(tokenService).issue(eq(4L), eq(TokenType.EMAIL_CHANGE), eq(null), eq(identityHasher.pseudonym("new@example.com")));
        verify(mailer).sendEmailChange("new@example.com", "alice", "change-tok-2", "en");
        verify(tokenService).issue(eq(4L), eq(TokenType.EMAIL_CHANGE_CANCEL), eq(null),
                eq(identityHasher.pseudonym("new@example.com")));
        verify(mailer).sendEmailChangeRequested("old@example.com", "alice", "n***@e***.com", "cancel-tok-2", "en");
        verify(rateLimiter).checkEmailChangeForUser(4L);
        verify(rateLimiter).checkEmailConfirmIp(CLIENT_IP);
        verify(rateLimiter).checkMailForEmail("new@example.com");
    }

    @Test
    void anAddressHeldOnlyByAnUnactivatedRegistrationCanStillBeRequested() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        UserAccount user = UserAccount.builder().id(4L).username("alice").email("old@example.com")
                .password(bcrypt.encode("Right-Pass-1!")).role("VIEWER")
                .activatedAt(Instant.now()).emailVerifiedAt(Instant.now()).locale("en").build();
        UserAccount squatter = UserAccount.builder().id(5L).username("sq").email("held@example.com")
                .role("VIEWER").build();
        when(repository.findByIdForUpdate(4L)).thenReturn(Optional.of(user));
        when(repository.findByEmailIgnoreCase("held@example.com")).thenReturn(Optional.of(squatter));
        when(repository.saveAndFlush(any(UserAccount.class))).thenAnswer(inv -> inv.getArgument(0));
        AuthService service = authService(repository, bcrypt, new JwtService(SECRET, 60_000));

        var updated = service.updateProfile(
                4L, new UpdateProfileRequest("alice", "held@example.com", "Right-Pass-1!"), CLIENT_IP);

        assertThat(updated.emailPending()).isEqualTo("held@example.com");
        squatter.setActivatedAt(Instant.now());
        assertThatThrownBy(() -> service.updateProfile(
                4L, new UpdateProfileRequest("alice", "held@example.com", "Right-Pass-1!"), CLIENT_IP))
                .isInstanceOf(ConflictException.class)
                .hasFieldOrPropertyWithValue("errorCode", "EMAIL_TAKEN");
    }

    @Test
    void passwordlessAccountCannotChangeEmailDirectly() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        UserAccount googleOnly = UserAccount.builder().id(8L).username("guser").email("g@gmail.com")
                .password(null).role("VIEWER").activatedAt(Instant.now()).emailVerifiedAt(Instant.now()).build();
        when(repository.findByIdForUpdate(8L)).thenReturn(Optional.of(googleOnly));
        AuthService service = authService(repository, bcrypt, new JwtService(SECRET, 60_000));

        assertThatThrownBy(() -> service.updateProfile(8L, new UpdateProfileRequest("guser", "other@gmail.com"), CLIENT_IP))
                .isInstanceOf(ConflictException.class)
                .hasFieldOrPropertyWithValue("errorCode", "PASSWORD_REQUIRED");
    }

    @Test
    void localeUpdateRequiresNoPasswordAndRejectsUnsupportedLocales() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        UserAccount user = UserAccount.builder().id(4L).username("alice").email("alice@example.com")
                .password(null).role("VIEWER").locale("tr").activatedAt(Instant.now()).emailVerifiedAt(Instant.now()).build();
        when(repository.findById(4L)).thenReturn(Optional.of(user));
        when(repository.findByIdForUpdate(4L)).thenReturn(Optional.of(user));
        when(repository.saveAndFlush(any(UserAccount.class))).thenAnswer(inv -> inv.getArgument(0));
        AuthService service = authService(repository, bcrypt, new JwtService(SECRET, 60_000));

        var updated = service.updateProfile(4L, new UpdateProfileRequest("alice", null, null, "EN"), CLIENT_IP);
        assertThat(updated.locale()).isEqualTo("en");
        assertThat(updated.email()).isEqualTo("alice@example.com");
        assertThat(updated.hasPassword()).isFalse();

        var profile = service.getProfile(4L);
        assertThat(profile.locale()).isEqualTo("en");
        assertThat(profile.hasPassword()).isFalse();
        assertThat(profile.emailPending()).isNull();

        assertThatThrownBy(() -> service.updateProfile(4L, new UpdateProfileRequest("alice", null, null, "de"), CLIENT_IP))
                .isInstanceOf(FaultLensException.class)
                .hasFieldOrPropertyWithValue("errorCode", "INVALID_LOCALE");
    }

    @Test
    void deletedAccountIsRejectedOnLoginAndRefresh() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        UserAccount deleted = UserAccount.builder().id(9L).username("deleted-9").password(bcrypt.encode("Pass-1!"))
                .role("VIEWER").activatedAt(Instant.now()).deletedAt(Instant.now()).build();
        when(repository.findByUsernameIgnoreCase("deleted-9")).thenReturn(Optional.of(deleted));
        when(repository.findById(9L)).thenReturn(Optional.of(deleted));
        when(refreshTokens.consumeSession("refresh-del"))
                .thenReturn(Optional.of(new RefreshTokenStore.ConsumedSession(9L, 1L)));
        AuthService service = authService(repository, bcrypt, new JwtService(SECRET, 60_000));

        assertThatThrownBy(() -> service.login(new LoginRequest("deleted-9", "Pass-1!")))
                .isInstanceOf(BadCredentialsException.class);
        assertThatThrownBy(() -> service.refresh("refresh-del"))
                .isInstanceOf(BadCredentialsException.class);
    }

    @Test
    void revokeAllSessionsDropsThePendingEmailChangeAndRevokesStrictly() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        when(repository.findByIdForUpdate(4L)).thenReturn(Optional.of(
                UserAccount.builder().id(4L).username("alice").role("VIEWER").build()));
        AuthService service = authService(repository, bcrypt, new JwtService(SECRET, 60_000));

        service.revokeAllSessions(4L);

        verify(accountRecovery).onRecovery(4L);
        verify(refreshTokens).revokeAllStrict(4L);
    }

    @Test
    void aDeletedAccountCanNeitherSignOutEverywhereNorChangeItsPassword() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        when(repository.findByIdForUpdate(4L)).thenReturn(Optional.of(UserAccount.builder().id(4L)
                .username("deleted-4").role("VIEWER").deletedAt(Instant.now()).build()));
        AuthService service = authService(repository, bcrypt, new JwtService(SECRET, 60_000));

        assertThatThrownBy(() -> service.revokeAllSessions(4L)).isInstanceOf(BadCredentialsException.class);
        assertThatThrownBy(() -> service.changePassword(4L, new ChangePasswordRequest("a", "Brand-New-2!")))
                .isInstanceOf(BadCredentialsException.class);
        verify(repository, never()).saveAndFlush(any());
        verifyNoInteractions(accountRecovery, refreshTokens);
    }

    @Test
    void changePasswordBurnsOpenResetTokensAndFailsClosedWhenSessionRevocationFails() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        UserAccount user = UserAccount.builder().id(4L).username("alice")
                .password(bcrypt.encode("Initial-Pass-1!")).role("VIEWER").build();
        when(repository.findById(4L)).thenReturn(Optional.of(user));
        when(repository.findByIdForUpdate(4L)).thenReturn(Optional.of(user));
        when(repository.saveAndFlush(any(UserAccount.class))).thenAnswer(inv -> inv.getArgument(0));
        AuthService service = authService(repository, bcrypt, new JwtService(SECRET, 60_000));

        service.changePassword(4L, new ChangePasswordRequest("Initial-Pass-1!", "Brand-New-2!"));
        var order = org.mockito.Mockito.inOrder(repository, tokenService, accountRecovery, refreshTokens);
        order.verify(repository).saveAndFlush(user);
        order.verify(tokenService).burnOpenTokens(4L, TokenType.PASSWORD_RESET, TokenType.ACCOUNT_DELETE);
        order.verify(accountRecovery).onRecovery(4L, false);
        order.verify(refreshTokens).revokeAllStrict(4L);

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

        var response = service.updateProfile(4L, new UpdateProfileRequest("  Mahir.Dev ", null), CLIENT_IP);
        assertThat(response.username()).isEqualTo("mahir.dev");

        assertThatThrownBy(() -> service.updateProfile(4L, new UpdateProfileRequest("alice@corp.com", null), CLIENT_IP))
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

        // Keeping the legacy username (even setting own username as own pending email) is permitted and not rewritten.
        var kept = service.updateProfile(
                7L, new UpdateProfileRequest("alice@corp.com", "alice@corp.com", "Legacy-Pass-1!"), CLIENT_IP);
        assertThat(kept.username()).isEqualTo("alice@corp.com");
        assertThat(kept.email()).isNull();
        assertThat(kept.emailPending()).isEqualTo("alice@corp.com");

        // Changing to another invalid username is rejected.
        assertThatThrownBy(() -> service.updateProfile(7L, new UpdateProfileRequest("other@corp.com", "alice@corp.com"), CLIENT_IP))
                .isInstanceOf(FaultLensException.class)
                .hasFieldOrPropertyWithValue("errorCode", "INVALID_USERNAME");
    }

    @Test
    void profileUpdateRejectsCrossColumnEmailAndUsernameCollisions() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        UserAccount caller = UserAccount.builder().id(4L).username("bob")
                .password(bcrypt.encode("Bob-Pass-1!")).role("VIEWER").build();
        UserAccount alice = UserAccount.builder().id(5L).username("alice@corp.com").email("legacy-name")
                .password("hash").role("VIEWER").activatedAt(Instant.now()).build();
        when(repository.findById(4L)).thenReturn(Optional.of(caller));
        when(repository.findByIdForUpdate(4L)).thenReturn(Optional.of(caller));
        when(repository.findByUsernameIgnoreCase("alice@corp.com")).thenReturn(Optional.of(alice));
        when(repository.findByEmailIgnoreCase("legacy-name")).thenReturn(Optional.of(alice));
        AuthService service = authService(repository, bcrypt, new JwtService(SECRET, 60_000));

        assertThatThrownBy(() -> service.updateProfile(
                4L, new UpdateProfileRequest("bob", "alice@corp.com", "Bob-Pass-1!"), CLIENT_IP))
                .isInstanceOf(ConflictException.class)
                .hasFieldOrPropertyWithValue("errorCode", "EMAIL_TAKEN");

        assertThatThrownBy(() -> service.updateProfile(4L, new UpdateProfileRequest("legacy-name", null), CLIENT_IP))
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
        assertThatThrownBy(() -> service.updateProfile(4L, new UpdateProfileRequest("email_user", null), CLIENT_IP))
                .isInstanceOf(ConflictException.class)
                .hasFieldOrPropertyWithValue("errorCode", "USERNAME_TAKEN");

        // Unrelated check constraint mentioning "email" is not disguised as EMAIL_TAKEN or USERNAME_TAKEN.
        when(repository.saveAndFlush(any(UserAccount.class))).thenThrow(new DataIntegrityViolationException(
                "new row for relation \"users\" violates check constraint \"users_email_not_blank\""));
        assertThatThrownBy(() -> service.updateProfile(
                4L, new UpdateProfileRequest("email_user", "a@example.com", "Admin-Pass-1!"), CLIENT_IP))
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
                4L, new UpdateProfileRequest("alice", "victim@gma\u0130l.com", "Right-Pass-1!"), CLIENT_IP))
                .isInstanceOf(FaultLensException.class)
                .hasFieldOrPropertyWithValue("errorCode", "INVALID_EMAIL");
        verify(repository, never()).saveAndFlush(any(UserAccount.class));

        // Case-only edit: same address -> no password, still verified, stored lower-case, nobody notified.
        var updated = service.updateProfile(4L, new UpdateProfileRequest("alice", "  Victim@GMAIL.com "), CLIENT_IP);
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
        when(repository.findByIdForUpdate(4L)).thenReturn(Optional.of(user));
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

    @Test
    void profileUpdateLeavesUsernameUnchangedWhenOmittedAndRejectsBlankUsername() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        JwtService jwtService = new JwtService(SECRET, 60_000);
        UserAccount legacy = UserAccount.builder().id(4L).username("alice@corp.com").email("alice@corp.com")
                .password(null).role("VIEWER").locale("tr").activatedAt(Instant.now()).emailVerifiedAt(Instant.now()).build();
        when(repository.findByIdForUpdate(4L)).thenReturn(Optional.of(legacy));
        when(repository.saveAndFlush(any(UserAccount.class))).thenAnswer(inv -> inv.getArgument(0));
        AuthService service = authService(repository, bcrypt, jwtService);

        var updated = service.updateProfile(4L, new UpdateProfileRequest(null, null, null, "en"), CLIENT_IP);
        assertThat(updated.username()).isEqualTo("alice@corp.com");
        assertThat(updated.locale()).isEqualTo("en");
        assertThat(updated.email()).isEqualTo("alice@corp.com");
        assertThat(jwtService.parse(updated.token()).get("username", String.class)).isEqualTo("alice@corp.com");

        assertThatThrownBy(() -> service.updateProfile(4L, new UpdateProfileRequest("   ", null, null, "tr"), CLIENT_IP))
                .isInstanceOf(FaultLensException.class)
                .hasFieldOrPropertyWithValue("errorCode", "INVALID_USERNAME");
    }

    @Test
    void loginRejectsWithoutRecordingFailureWhenPasswordHashChangedDuringBcrypt() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        UserAccount before = UserAccount.builder().id(4L).username("alice").password("old-hash").role("VIEWER")
                .activatedAt(Instant.now()).build();
        UserAccount after = UserAccount.builder().id(4L).username("alice").password("new-hash").role("VIEWER")
                .activatedAt(Instant.now()).build();
        when(repository.findByUsernameIgnoreCase("alice")).thenReturn(Optional.of(before));
        stubFreshUser(after);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        when(encoder.matches("old-pass", "old-hash")).thenReturn(true);
        AuthService service = authService(repository, encoder, new JwtService(SECRET, 60_000));

        assertThatThrownBy(() -> service.login(new LoginRequest("alice", "old-pass")))
                .isInstanceOf(BadCredentialsException.class)
                .hasMessage("Invalid username or password");
        verify(loginLimiter, never()).recordFailure(any(), any());
        verify(loginLimiter, never()).reset(any(), any());
        verify(refreshTokens, never()).issue(any(Long.class));
    }

    @Test
    void profileEmailLimitersRunBeforeEmailTakenLookupAndRenameRespectsReservedUsernames() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        UserAccount caller = UserAccount.builder().id(4L).username("alice").email("alice@example.test")
                .password(bcrypt.encode("Right-Pass-1!")).role("VIEWER")
                .activatedAt(Instant.now()).emailVerifiedAt(Instant.now()).build();
        UserAccount other = UserAccount.builder().id(5L).username("bob").email("bob@example.test")
                .activatedAt(Instant.now()).build();
        when(repository.findByIdForUpdate(4L)).thenReturn(Optional.of(caller));
        when(repository.findByEmailIgnoreCase("bob@example.test")).thenReturn(Optional.of(other));
        AuthService service = authService(repository, bcrypt, new JwtService(SECRET, 60_000));

        assertThatThrownBy(() -> service.updateProfile(
                4L, new UpdateProfileRequest("alice", "bob@example.test", "Right-Pass-1!"), CLIENT_IP))
                .isInstanceOf(ConflictException.class)
                .hasFieldOrPropertyWithValue("errorCode", "EMAIL_TAKEN");
        var order = org.mockito.Mockito.inOrder(rateLimiter, repository);
        order.verify(rateLimiter).checkEmailChangeForUser(4L);
        order.verify(rateLimiter).checkEmailConfirmIp(CLIENT_IP);
        order.verify(rateLimiter).checkMailForEmail("bob@example.test");
        order.verify(repository).findByEmailIgnoreCase("bob@example.test");

        when(usernameReservations.isReservedByOther("reserved-name", null)).thenReturn(true);
        assertThatThrownBy(() -> service.updateProfile(
                4L, new UpdateProfileRequest("reserved-name", null), CLIENT_IP))
                .isInstanceOf(ConflictException.class)
                .hasFieldOrPropertyWithValue("errorCode", "USERNAME_TAKEN");
    }

    @Test
    void forcedFirstPasswordChangeOfNewStaffAccountPreservesPendingEmailWhileRealRecoveryDropsIt() {
        UserAccountRepository repository = mock(UserAccountRepository.class);
        UserAccount staff = UserAccount.builder().id(12L).username("newstaff").email(null)
                .pendingEmail("staff@corp.test").password(bcrypt.encode("Temp-Pass-1!")).role("VIEWER")
                .activatedAt(Instant.now()).mustChangePassword(true).managedByWorkspaceId(5L).build();
        when(repository.findByIdForUpdate(12L)).thenReturn(Optional.of(staff));
        when(repository.saveAndFlush(any(UserAccount.class))).thenAnswer(inv -> inv.getArgument(0));
        AuthService service = authService(repository, bcrypt, new JwtService(SECRET, 60_000));

        service.changePassword(12L, new ChangePasswordRequest("Temp-Pass-1!", "Own-Pass-2!"));
        verify(accountRecovery).onRecovery(12L, true);

        // Next password change (mustChangePassword is now false) IS a real recovery -> drops pending_email.
        service.changePassword(12L, new ChangePasswordRequest("Own-Pass-2!", "Own-Pass-3!"));
        verify(accountRecovery).onRecovery(12L, false);
    }
}
