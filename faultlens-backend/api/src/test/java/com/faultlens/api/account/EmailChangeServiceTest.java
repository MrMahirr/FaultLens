package com.faultlens.api.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faultlens.api.account.AuthTokenService.ConsumeResult;
import com.faultlens.api.account.AuthTokenService.ConsumeStatus;
import com.faultlens.api.account.AuthTokenService.TokenType;
import com.faultlens.api.dto.AuthDtos.ConfirmEmailRequest;
import com.faultlens.api.mail.AccountMailer;
import com.faultlens.api.security.RateLimitExceededException;
import com.faultlens.common.exception.ConflictException;
import com.faultlens.common.exception.FaultLensException;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class EmailChangeServiceTest {
    private static final String SECRET = "faultlens-test-secret-needs-at-least-256-bits-value";
    private static final String CLIENT_IP = "203.0.113.10";

    private AuthTokenService tokenService;
    private AuthRateLimiter rateLimiter;
    private IdentityHasher identityHasher;
    private AccountMailer mailer;
    private PendingEmailChange pendingEmailChange;
    private PendingAccountCleaner pendingAccountCleaner;
    private JdbcTemplate jdbc;
    private EmailChangeService service;

    @BeforeEach
    void setUp() {
        tokenService = mock(AuthTokenService.class);
        rateLimiter = mock(AuthRateLimiter.class);
        identityHasher = new IdentityHasher("test-pepper", SECRET, new MockEnvironment());
        mailer = mock(AccountMailer.class);
        pendingEmailChange = mock(PendingEmailChange.class);
        pendingAccountCleaner = mock(PendingAccountCleaner.class);
        jdbc = mock(JdbcTemplate.class);
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any(TransactionDefinition.class))).thenAnswer(inv -> new SimpleTransactionStatus());
        TransactionTemplate transaction = new TransactionTemplate(txManager);
        service = new EmailChangeService(
                new AuthProperties(),
                tokenService,
                rateLimiter,
                identityHasher,
                mailer,
                pendingEmailChange,
                pendingAccountCleaner,
                jdbc,
                transaction);
    }

    @Test
    void previewAcceptsOpenConfirmAndCancelTokensWithoutConsuming() throws Exception {
        String pending = "new.addr@example.test";
        String bound = identityHasher.pseudonym(pending);
        stubUserQuery(7L, "alice", "old@example.test", pending, "en", true, false);

        when(tokenService.inspect("confirm-tok", TokenType.EMAIL_CHANGE))
                .thenReturn(new ConsumeResult(ConsumeStatus.VALID, 7L));
        when(tokenService.boundHash("confirm-tok", TokenType.EMAIL_CHANGE)).thenReturn(Optional.of(bound));

        var confirmPreview = service.preview(new ConfirmEmailRequest("confirm-tok"), CLIENT_IP);
        assertThat(confirmPreview.username()).isEqualTo("alice");
        assertThat(confirmPreview.newEmailMasked()).isEqualTo("n***@e***.test");

        when(tokenService.inspect("cancel-tok", TokenType.EMAIL_CHANGE))
                .thenReturn(new ConsumeResult(ConsumeStatus.NOT_FOUND, null));
        when(tokenService.inspect("cancel-tok", TokenType.EMAIL_CHANGE_CANCEL))
                .thenReturn(new ConsumeResult(ConsumeStatus.VALID, 7L));
        when(tokenService.boundHash("cancel-tok", TokenType.EMAIL_CHANGE_CANCEL)).thenReturn(Optional.of(bound));

        var cancelPreview = service.preview(new ConfirmEmailRequest("cancel-tok"), CLIENT_IP);
        assertThat(cancelPreview.username()).isEqualTo("alice");
        assertThat(cancelPreview.newEmailMasked()).isEqualTo("n***@e***.test");

        verify(tokenService, never()).reserveAttempt(anyString(), any(), anyInt());
        verify(tokenService, never()).consumeDetailed(anyString(), any());
    }

    @Test
    void previewRejectsExpiredUsedAndUnboundCancelTokens() {
        when(tokenService.inspect("expired-cancel", TokenType.EMAIL_CHANGE))
                .thenReturn(new ConsumeResult(ConsumeStatus.NOT_FOUND, null));
        when(tokenService.inspect("expired-cancel", TokenType.EMAIL_CHANGE_CANCEL))
                .thenReturn(new ConsumeResult(ConsumeStatus.EXPIRED, 7L));
        assertThatThrownBy(() -> service.preview(new ConfirmEmailRequest("expired-cancel"), CLIENT_IP))
                .isInstanceOf(FaultLensException.class)
                .hasFieldOrPropertyWithValue("errorCode", "TOKEN_EXPIRED");

        when(tokenService.inspect("used-cancel", TokenType.EMAIL_CHANGE))
                .thenReturn(new ConsumeResult(ConsumeStatus.NOT_FOUND, null));
        when(tokenService.inspect("used-cancel", TokenType.EMAIL_CHANGE_CANCEL))
                .thenReturn(new ConsumeResult(ConsumeStatus.ALREADY_USED, 7L));
        assertThatThrownBy(() -> service.preview(new ConfirmEmailRequest("used-cancel"), CLIENT_IP))
                .isInstanceOf(FaultLensException.class)
                .hasFieldOrPropertyWithValue("errorCode", "INVALID_TOKEN");

        when(tokenService.inspect("stale-cancel", TokenType.EMAIL_CHANGE))
                .thenReturn(new ConsumeResult(ConsumeStatus.NOT_FOUND, null));
        when(tokenService.inspect("stale-cancel", TokenType.EMAIL_CHANGE_CANCEL))
                .thenReturn(new ConsumeResult(ConsumeStatus.VALID, 7L));
        when(tokenService.boundHash("stale-cancel", TokenType.EMAIL_CHANGE_CANCEL))
                .thenReturn(Optional.of(identityHasher.pseudonym("old.pending@example.test")));
        stubUserQuery(7L, "alice", "old@example.test", "newer.pending@example.test", "en", true, false);
        assertThatThrownBy(() -> service.preview(new ConfirmEmailRequest("stale-cancel"), CLIENT_IP))
                .isInstanceOf(FaultLensException.class)
                .hasFieldOrPropertyWithValue("errorCode", "INVALID_TOKEN");
    }

    @Test
    void confirmRaceDiscardsPendingOnlyUnderRowLockWhenPendingStillMatchesToken() {
        String pending = "taken@example.test";
        String bound = identityHasher.pseudonym(pending);
        when(tokenService.inspect("tok-race", TokenType.EMAIL_CHANGE))
                .thenReturn(new ConsumeResult(ConsumeStatus.VALID, 7L));
        when(tokenService.reserveAttempt(eq("tok-race"), eq(TokenType.EMAIL_CHANGE), anyInt()))
                .thenReturn(OptionalInt.of(1));
        when(tokenService.boundHash("tok-race", TokenType.EMAIL_CHANGE)).thenReturn(Optional.of(bound));
        when(tokenService.consumeDetailed("tok-race", TokenType.EMAIL_CHANGE))
                .thenReturn(new ConsumeResult(ConsumeStatus.CONSUMED, 7L));
        stubUserQuery(7L, "alice", "old@example.test", pending, "en", true, true);
        when(jdbc.query(contains("WHERE id <> ?"), any(RowMapper.class),
                eq(7L), eq(pending), eq(pending))).thenReturn(List.of());
        when(jdbc.update(contains("UPDATE users"), eq(pending), any(Timestamp.class), eq(7L)))
                .thenThrow(new DataIntegrityViolationException("idx_users_email_lower"));

        assertThatThrownBy(() -> service.confirmEmailChange(new ConfirmEmailRequest("tok-race"), CLIENT_IP))
                .isInstanceOf(ConflictException.class)
                .hasFieldOrPropertyWithValue("errorCode", "EMAIL_TAKEN");

        verify(pendingEmailChange).discard(7L);
    }

    @Test
    void confirmRaceDoesNotDiscardNewerPendingEmailWhenPendingChangedMeanwhile() {
        String oldPending = "first@example.test";
        String newerPending = "second@example.test";
        String oldBound = identityHasher.pseudonym(oldPending);
        when(tokenService.inspect("tok-race", TokenType.EMAIL_CHANGE))
                .thenReturn(new ConsumeResult(ConsumeStatus.VALID, 7L));
        when(tokenService.reserveAttempt(eq("tok-race"), eq(TokenType.EMAIL_CHANGE), anyInt()))
                .thenReturn(OptionalInt.of(1));
        when(tokenService.boundHash("tok-race", TokenType.EMAIL_CHANGE)).thenReturn(Optional.of(oldBound));
        when(tokenService.consumeDetailed("tok-race", TokenType.EMAIL_CHANGE))
                .thenReturn(new ConsumeResult(ConsumeStatus.CONSUMED, 7L));
        when(jdbc.query(contains("FOR UPDATE"), any(RowMapper.class), eq(7L)))
                .thenAnswer(inv -> List.of(mapUser(inv.getArgument(1), "alice", "old@example.test", oldPending, "en", true)))
                .thenAnswer(inv -> List.of(mapUser(inv.getArgument(1), "alice", "old@example.test", newerPending, "en", true)));
        when(jdbc.query(contains("WHERE id <> ?"), any(RowMapper.class),
                eq(7L), eq(oldPending), eq(oldPending))).thenReturn(List.of());
        when(jdbc.update(contains("UPDATE users"), eq(oldPending), any(Timestamp.class), eq(7L)))
                .thenThrow(new DataIntegrityViolationException("idx_users_email_lower"));

        assertThatThrownBy(() -> service.confirmEmailChange(new ConfirmEmailRequest("tok-race"), CLIENT_IP))
                .isInstanceOf(ConflictException.class)
                .hasFieldOrPropertyWithValue("errorCode", "EMAIL_TAKEN");

        verify(pendingEmailChange, never()).discard(anyLong());
    }

    /** It was there, then a purge removed it: the address is free. Confirmed instead, it is taken. */
    @Test
    void aRegistrationThatGoesMeanwhileFreesTheAddressAndOneThatIsConfirmedKeepsIt() {
        String pending = "busy@example.test";
        when(tokenService.inspect("tok", TokenType.EMAIL_CHANGE)).thenReturn(new ConsumeResult(ConsumeStatus.VALID, 7L));
        when(tokenService.reserveAttempt(eq("tok"), eq(TokenType.EMAIL_CHANGE), anyInt())).thenReturn(OptionalInt.of(1));
        when(tokenService.boundHash("tok", TokenType.EMAIL_CHANGE))
                .thenReturn(Optional.of(identityHasher.pseudonym(pending)));
        when(tokenService.consumeDetailed("tok", TokenType.EMAIL_CHANGE))
                .thenReturn(new ConsumeResult(ConsumeStatus.CONSUMED, 7L));
        when(jdbc.update(contains("UPDATE users"), eq(pending), any(Timestamp.class), eq(7L))).thenReturn(1);
        stubUserQuery(7L, "alice", "old@example.test", pending, "en", true, true);
        when(pendingAccountCleaner.deletePendingAndReleaseUsername(9L, "squatter")).thenReturn(false);

        stubHolders(pending, false, null);
        assertThat(service.confirmEmailChange(new ConfirmEmailRequest("tok"), CLIENT_IP)).isNotNull();
        verify(pendingEmailChange, never()).discard(anyLong());

        stubHolders(pending, false, true);
        assertThatThrownBy(() -> service.confirmEmailChange(new ConfirmEmailRequest("tok"), CLIENT_IP))
                .isInstanceOf(ConflictException.class).hasFieldOrPropertyWithValue("errorCode", "EMAIL_TAKEN");
        verify(pendingEmailChange).discard(7L);
    }

    @Test
    void trySendInitialConfirmationSkipsWithoutMailServerOrWhenRateLimitedAndSendsOtherwise() {
        when(mailer.isConfigured()).thenReturn(false);
        service.trySendInitialConfirmation(11L, 7L, "staff", "staff@corp.test", null);
        verify(tokenService, never()).issue(anyLong(), any(), any(), any());
        verify(mailer, never()).sendEmailChange(any(), any(), any(), any());

        when(mailer.isConfigured()).thenReturn(true);
        org.mockito.Mockito.doThrow(new RateLimitExceededException(60, "limited"))
                .when(rateLimiter).checkInvitationMail(11L, "busy@corp.test");
        service.trySendInitialConfirmation(11L, 7L, "staff", "busy@corp.test", null);
        verify(tokenService, never()).issue(anyLong(), any(), any(), any());
        verify(mailer, never()).sendEmailChange(any(), any(), any(), any());

        when(tokenService.issue(eq(7L), eq(TokenType.EMAIL_CHANGE), eq(null), eq(identityHasher.pseudonym("ok@corp.test"))))
                .thenReturn("tok-staff-1");
        service.trySendInitialConfirmation(11L, 7L, "staff", "ok@corp.test", null);
        verify(rateLimiter).checkInvitationMail(11L, "ok@corp.test");
        verify(rateLimiter, never()).checkMailForEmail(anyString());
        verify(mailer).sendEmailChange("ok@corp.test", "staff", "tok-staff-1", null);
        verify(mailer, never()).sendEmailChangeRequested(any(), any(), any(), any(), any());
    }

    /** Who holds the address when it is first read and when it is read again: activated or not, null for nobody. */
    @SuppressWarnings("unchecked")
    private void stubHolders(String address, Boolean first, Boolean second) {
        when(jdbc.query(contains("WHERE id <> ?"), any(RowMapper.class),
                eq(7L), eq(address), eq(address)))
                .thenAnswer(inv -> holder(inv.getArgument(1), first))
                .thenAnswer(inv -> holder(inv.getArgument(1), second));
    }

    private static List<Object> holder(RowMapper<?> mapper, Boolean activated) throws Exception {
        if (activated == null) {
            return List.of();
        }
        ResultSet rs = mock(ResultSet.class);
        when(rs.getLong("id")).thenReturn(9L);
        when(rs.getString("username")).thenReturn("squatter");
        when(rs.getBoolean("activated")).thenReturn(activated);
        return List.of(mapper.mapRow(rs, 0));
    }

    @SuppressWarnings("unchecked")
    private void stubUserQuery(
            long userId, String username, String email, String pendingEmail, String locale, boolean activated, boolean forUpdate) {
        String matcher = forUpdate ? "FOR UPDATE" : "deleted_at IS NULL";
        when(jdbc.query(contains(matcher), any(RowMapper.class), eq(userId)))
                .thenAnswer(inv -> List.of(mapUser(inv.getArgument(1), username, email, pendingEmail, locale, activated)));
    }

    private static Object mapUser(
            RowMapper<?> mapper, String username, String email, String pendingEmail, String locale, boolean activated) {
        try {
            ResultSet rs = mock(ResultSet.class);
            when(rs.getString("username")).thenReturn(username);
            when(rs.getString("email")).thenReturn(email);
            when(rs.getString("pending_email")).thenReturn(pendingEmail);
            when(rs.getString("locale")).thenReturn(locale);
            when(rs.getTimestamp("activated_at")).thenReturn(activated ? Timestamp.from(Instant.now()) : null);
            return mapper.mapRow(rs, 0);
        } catch (Exception ex) {
            throw new RuntimeException(ex);
        }
    }
}
