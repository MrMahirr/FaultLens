package com.faultlens.api.account;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faultlens.api.account.AccountPasswordLock.CheckResult;
import com.faultlens.api.account.AccountPasswordLock.Status;
import com.faultlens.api.account.AuthTokenService.ConsumeResult;
import com.faultlens.api.account.AuthTokenService.ConsumeStatus;
import com.faultlens.api.account.AuthTokenService.TokenType;
import com.faultlens.api.dto.AuthDtos.VerifyEmailRequest;
import com.faultlens.api.mail.AccountMailer;
import com.faultlens.api.model.UserAccount;
import com.faultlens.api.repository.UserAccountRepository;
import com.faultlens.api.service.AuthService;
import com.faultlens.api.workspace.WorkspaceProvisioner;
import com.faultlens.common.exception.FaultLensException;
import java.time.Instant;
import java.util.Optional;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class RegistrationServiceTest {
    @Test
    void verifyEmailRejectsWithInvalidTokenWhenPasswordHashChangedDuringBcrypt() {
        AuthProperties properties = new AuthProperties();
        properties.setRegistrationEnabled(true);
        UserAccountRepository userRepository = mock(UserAccountRepository.class);
        PasswordEncoder passwordEncoder = mock(PasswordEncoder.class);
        AuthTokenService tokenService = mock(AuthTokenService.class);
        AuthRateLimiter rateLimiter = mock(AuthRateLimiter.class);
        UsernameReservationStore usernameReservations = mock(UsernameReservationStore.class);
        PendingAccountPolicy pendingAccounts = new PendingAccountPolicy(properties);
        PendingAccountCleaner pendingCleaner = mock(PendingAccountCleaner.class);
        AccountMailer mailer = mock(AccountMailer.class);
        WorkspaceProvisioner workspaceProvisioner = mock(WorkspaceProvisioner.class);
        AuthService authService = mock(AuthService.class);
        AccountPasswordLock passwordLock = mock(AccountPasswordLock.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any(TransactionDefinition.class))).thenAnswer(inv -> new SimpleTransactionStatus());

        RegistrationService service = new RegistrationService(
                properties, userRepository, passwordEncoder, tokenService, rateLimiter, usernameReservations,
                pendingAccounts, pendingCleaner, mailer, workspaceProvisioner, authService, passwordLock,
                jdbc, new TransactionTemplate(txManager));

        UserAccount pending = UserAccount.builder()
                .id(15L).username("alice").email("alice@example.test").password("old-hash")
                .createdAt(Instant.now()).activatedAt(null).emailVerifiedAt(null).build();
        UserAccount changed = UserAccount.builder()
                .id(15L).username("alice").email("alice@example.test").password("new-hash")
                .createdAt(Instant.now()).activatedAt(null).emailVerifiedAt(null).build();

        when(mailer.isConfigured()).thenReturn(true);
        when(tokenService.inspect("tok-1", TokenType.EMAIL_VERIFY))
                .thenReturn(new ConsumeResult(ConsumeStatus.VALID, 15L));
        when(userRepository.findById(15L)).thenReturn(Optional.of(pending));
        when(tokenService.reserveAttempt(eq("tok-1"), eq(TokenType.EMAIL_VERIFY), anyInt()))
                .thenReturn(OptionalInt.of(1));
        when(passwordEncoder.matches("pass-1", "old-hash")).thenReturn(true);
        when(passwordLock.lockAndVerifyHash(15L, "old-hash"))
                .thenReturn(new CheckResult(Status.PASSWORD_CHANGED, changed));

        assertThatThrownBy(() -> service.verifyEmail(new VerifyEmailRequest("tok-1", "pass-1"), "203.0.113.5"))
                .isInstanceOf(FaultLensException.class)
                .hasFieldOrPropertyWithValue("errorCode", "INVALID_TOKEN");

        verify(tokenService, never()).consumeDetailed(any(), any());
        verify(workspaceProvisioner, never()).provisionForNewAccount(anyLong(), any(), any(), any());
        verify(authService, never()).issueSession(any());
    }
}
