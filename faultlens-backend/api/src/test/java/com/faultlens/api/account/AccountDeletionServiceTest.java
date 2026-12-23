package com.faultlens.api.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faultlens.api.account.AccountPasswordLock.CheckResult;
import com.faultlens.api.account.AccountPasswordLock.Status;
import com.faultlens.api.exception.UnauthorizedException;
import com.faultlens.api.mail.AccountMailer;
import com.faultlens.api.model.UserAccount;
import com.faultlens.api.repository.UserAccountRepository;
import com.faultlens.api.security.LoginAttemptLimiter;
import com.faultlens.api.security.RefreshTokenStore;
import com.faultlens.api.service.AccountNameScrubber;
import com.faultlens.api.service.AuthService;
import com.faultlens.api.workspace.DefaultWorkspaceMembership;
import com.faultlens.api.workspace.SoleOwnerException;
import com.faultlens.api.workspace.SuperOwners;
import com.faultlens.api.workspace.WorkspaceCatalog;
import com.faultlens.collector.service.CollectorOrchestrator;
import com.faultlens.common.exception.ConflictException;
import com.faultlens.common.exception.FaultLensException;
import com.faultlens.common.exception.ResourceNotFoundException;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/** Unit tests for platform administrator deletion routed through {@link AccountDeletionService#deleteByAdmin}. */
class AccountDeletionServiceTest {
    private UserAccountRepository userRepository;
    private AuthService authService;
    private AccountPasswordLock passwordLock;
    private RefreshTokenStore refreshTokens;
    private UsernameReservationStore usernameReservations;
    private LoginAttemptLimiter loginLimiter;
    private AccountMailer mailer;
    private ApplicationEventPublisher eventPublisher;
    private DefaultWorkspaceMembership defaultWorkspace;
    private AccountNameScrubber nameScrubber;
    private JdbcTemplate jdbc;
    private SuperOwners superOwners;
    private WorkspaceCatalog workspaceCatalog;
    private CollectorOrchestrator collector;
    private AccountDeletionService service;

    @BeforeEach
    void setUp() {
        userRepository = mock(UserAccountRepository.class);
        authService = mock(AuthService.class);
        passwordLock = mock(AccountPasswordLock.class);
        refreshTokens = mock(RefreshTokenStore.class);
        usernameReservations = mock(UsernameReservationStore.class);
        loginLimiter = mock(LoginAttemptLimiter.class);
        mailer = mock(AccountMailer.class);
        eventPublisher = mock(ApplicationEventPublisher.class);
        defaultWorkspace = mock(DefaultWorkspaceMembership.class);
        nameScrubber = mock(AccountNameScrubber.class);
        jdbc = mock(JdbcTemplate.class);
        superOwners = mock(SuperOwners.class);
        workspaceCatalog = mock(WorkspaceCatalog.class);
        collector = mock(CollectorOrchestrator.class);
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any(TransactionDefinition.class))).thenAnswer(inv -> new SimpleTransactionStatus());
        service = new AccountDeletionService(
                userRepository,
                authService,
                passwordLock,
                new AuthProperties(),
                mock(AuthTokenService.class),
                mock(AuthRateLimiter.class),
                refreshTokens,
                usernameReservations,
                loginLimiter,
                mailer,
                eventPublisher,
                defaultWorkspace,
                nameScrubber,
                jdbc,
                new TransactionTemplate(txManager),
                superOwners,
                workspaceCatalog,
                collector,
                30);
    }

    @Test
    void rejectsStaleActingAdminBeforeLockingTarget() {
        doThrow(new AccessDeniedException("The acting user is no longer an admin"))
                .when(defaultWorkspace).lockAndVerifyActingAdmin(2L);

        assertThatThrownBy(() -> service.deleteByAdmin(3L, 2L))
                .isInstanceOf(AccessDeniedException.class);
        verify(userRepository, never()).findByIdForUpdate(anyLong());
    }

    @Test
    void rejectsMissingOrAlreadyDeletedUser() {
        when(userRepository.findByIdForUpdate(3L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.deleteByAdmin(3L, 1L))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasFieldOrPropertyWithValue("errorCode", "USER_NOT_FOUND");

        UserAccount deleted = UserAccount.builder().id(4L).username("deleted-4").role("VIEWER")
                .deletedAt(Instant.now()).build();
        when(userRepository.findByIdForUpdate(4L)).thenReturn(Optional.of(deleted));
        assertThatThrownBy(() -> service.deleteByAdmin(4L, 1L))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasFieldOrPropertyWithValue("errorCode", "USER_NOT_FOUND");
    }

    @Test
    void rejectsSelfDeleteWithCannotDeleteSelf() {
        UserAccount self = UserAccount.builder().id(1L).username("admin").role("ADMIN").platformAdmin(true).build();
        when(userRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(self));

        assertThatThrownBy(() -> service.deleteByAdmin(1L, 1L))
                .isInstanceOf(FaultLensException.class)
                .hasFieldOrPropertyWithValue("errorCode", "CANNOT_DELETE_SELF");
        verify(nameScrubber, never()).replaceStoredNames(anyLong(), anyString());
    }

    @Test
    void rejectsLastAdminWithLastAdminErrorCode() {
        UserAccount onlyAdmin = UserAccount.builder().id(2L).username("root").role("ADMIN").platformAdmin(true).build();
        when(userRepository.findByIdForUpdate(2L)).thenReturn(Optional.of(onlyAdmin));
        when(jdbc.queryForObject(contains("platform_admin AND deleted_at IS NULL"), eq(Boolean.class), eq(2L)))
                .thenReturn(false);

        assertThatThrownBy(() -> service.deleteByAdmin(2L, 1L))
                .isInstanceOf(FaultLensException.class)
                .hasFieldOrPropertyWithValue("errorCode", "LAST_ADMIN");
    }

    @Test
    void rejectsSoleOwnerOfMultiMemberWorkspaceWithSoleOwnerErrorCode() {
        UserAccount owner = UserAccount.builder().id(3L).username("alice").role("VIEWER").build();
        when(userRepository.findByIdForUpdate(3L)).thenReturn(Optional.of(owner));
        stubWorkspaces(3L, List.of(new WsRow(20L, "acme", "Acme Corp", "OWNER")));
        when(jdbc.queryForObject(contains("workspace_members WHERE workspace_id = ? AND user_id <> ?"),
                eq(Boolean.class), eq(20L), eq(3L))).thenReturn(true);
        when(jdbc.queryForObject(contains("role = 'OWNER' AND user_id <> ?"),
                eq(Boolean.class), eq(20L), eq(3L))).thenReturn(false);

        assertThatThrownBy(() -> service.deleteByAdmin(3L, 1L))
                .isInstanceOf(SoleOwnerException.class)
                .satisfies(ex -> {
                    SoleOwnerException sole = (SoleOwnerException) ex;
                    assertThat(sole.getErrorCode()).isEqualTo("SOLE_OWNER");
                    assertThat(sole.getWorkspaces()).containsExactly("Acme Corp");
                });
    }

    @Test
    void rejectsSoleNonOwnerMemberOfDefaultWorkspace() {
        UserAccount member = UserAccount.builder().id(3L).username("alice").role("VIEWER").build();
        when(userRepository.findByIdForUpdate(3L)).thenReturn(Optional.of(member));
        stubWorkspaces(3L, List.of(new WsRow(1L, "default", "Default", "MEMBER")));
        when(jdbc.queryForObject(contains("workspace_members WHERE workspace_id = ? AND user_id <> ?"),
                eq(Boolean.class), eq(1L), eq(3L))).thenReturn(false);

        assertThatThrownBy(() -> service.deleteByAdmin(3L, 1L))
                .isInstanceOf(ConflictException.class)
                .hasFieldOrPropertyWithValue("errorCode", "DEFAULT_WORKSPACE_OWNER");
    }

    @Test
    void deletesManagedAccountWithExactLockOrderNameScrubbingAndStrictSessionRevocation() {
        UserAccount managed = UserAccount.builder()
                .id(3L)
                .username("ali")
                .email("ali@example.test")
                .role("EDITOR")
                .managedByWorkspaceId(1L)
                .locale("en")
                .build();
        when(userRepository.findByIdForUpdate(3L)).thenReturn(Optional.of(managed));
        stubWorkspaces(3L, List.of(new WsRow(1L, "default", "Default", "MEMBER")));
        when(jdbc.queryForObject(contains("workspace_members WHERE workspace_id = ? AND user_id <> ?"),
                eq(Boolean.class), eq(1L), eq(3L))).thenReturn(true);
        when(jdbc.queryForObject(contains("lower(username) = lower(?)"), eq(Boolean.class), eq(3L), eq("deleted-3")))
                .thenReturn(false);

        service.deleteByAdmin(3L, 1L);

        var order = inOrder(defaultWorkspace, userRepository, nameScrubber, refreshTokens);
        order.verify(defaultWorkspace).lockAndVerifyActingAdmin(1L);
        order.verify(userRepository).findByIdForUpdate(3L);
        order.verify(defaultWorkspace).transferOwnershipIfNeeded(3L, 1L);
        order.verify(nameScrubber).replaceStoredNames(3L, "deleted-3");
        order.verify(refreshTokens).revokeAllStrict(3L);
        verify(usernameReservations).release("ali");
        verify(mailer).sendAccountDeleted("ali@example.test", "ali", "en");
    }

    /* ── Removal of a staff account by its workspace (P11 / 18) ── */

    @Test
    void aWorkspaceClosesItsStaffAccountInTheLockOrderWithItsRulesCheckedUnderTheLocks() {
        UserAccount staff = UserAccount.builder().id(3L).username("ali").role("VIEWER").managedByWorkspaceId(20L).build();
        when(userRepository.findByIdForUpdate(3L)).thenReturn(Optional.of(staff));
        stubWorkspaces(3L, List.of(new WsRow(20L, "acme", "Acme", "MEMBER")));
        when(jdbc.queryForObject(contains("workspace_members WHERE workspace_id = ? AND user_id <> ?"),
                eq(Boolean.class), eq(20L), eq(3L))).thenReturn(true);
        when(jdbc.queryForObject(contains("lower(username) = lower(?)"), eq(Boolean.class), eq(3L), eq("deleted-3")))
                .thenReturn(false);
        Runnable guard = org.mockito.Mockito.mock(Runnable.class);

        assertThat(service.deleteManagedAccount(3L, 20L, guard)).isTrue();

        var order = inOrder(defaultWorkspace, userRepository, jdbc, guard, nameScrubber, refreshTokens);
        order.verify(defaultWorkspace).lockDefaultWorkspace();
        order.verify(userRepository).findByIdForUpdate(3L);
        order.verify(jdbc).query(contains("FOR UPDATE OF w"), any(RowMapper.class), eq(3L));
        order.verify(guard).run();
        order.verify(nameScrubber).replaceStoredNames(3L, "deleted-3");
        order.verify(refreshTokens).revokeAllStrict(3L);
        verify(defaultWorkspace, never()).transferOwnershipIfNeeded(anyLong(), anyLong());
    }

    @Test
    void aRefusingGuardOrAnAccountNotManagedThereChangesNothing() {
        UserAccount staff = UserAccount.builder().id(3L).username("ali").role("VIEWER").managedByWorkspaceId(20L).build();
        when(userRepository.findByIdForUpdate(3L)).thenReturn(Optional.of(staff));
        stubWorkspaces(3L, List.of(new WsRow(20L, "acme", "Acme", "OWNER")));

        assertThatThrownBy(() -> service.deleteManagedAccount(3L, 20L, () -> {
            throw new ConflictException("last owner", "LAST_OWNER");
        })).hasFieldOrPropertyWithValue("errorCode", "LAST_OWNER");
        assertThat(service.deleteManagedAccount(3L, 21L, () -> {
            throw new AssertionError("not reached");
        })).isFalse();
        when(userRepository.findByIdForUpdate(4L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.deleteManagedAccount(4L, 20L, () -> { }))
                .hasFieldOrPropertyWithValue("errorCode", "MEMBER_NOT_FOUND");
        verify(nameScrubber, never()).replaceStoredNames(anyLong(), anyString());
        verify(refreshTokens, never()).revokeAllStrict(anyLong());
    }

    /* ── Orphaned staff accounts during workspace purge (P11 / 23) ── */

    @Test
    void orphanedStaffAccountOfPurgedWorkspaceIsDeletedWithStandardRules() {
        Instant now = Instant.parse("2026-12-22T12:00:00Z");
        UserAccount staff = UserAccount.builder().id(7L).username("staff7").role("VIEWER")
                .managedByWorkspaceId(20L).build();
        when(userRepository.findByIdForUpdate(7L)).thenReturn(Optional.of(staff));
        when(jdbc.queryForList(contains("FROM workspaces"), eq(Long.class), eq(20L), eq(1L), any(), any()))
                .thenReturn(List.of(20L));
        when(jdbc.queryForObject(contains("workspace_id <> ?"), eq(Boolean.class), eq(7L), eq(20L)))
                .thenReturn(false);
        when(jdbc.queryForObject(contains("lower(username) = lower(?)"), eq(Boolean.class), eq(7L), eq("deleted-7")))
                .thenReturn(false);

        assertThat(service.deleteOrphanedStaffAccount(7L, 20L, now, 30)).isTrue();

        var order = inOrder(defaultWorkspace, userRepository, nameScrubber, refreshTokens);
        order.verify(defaultWorkspace).lockDefaultWorkspace();
        order.verify(userRepository).findByIdForUpdate(7L);
        order.verify(nameScrubber).replaceStoredNames(7L, "deleted-7");
        order.verify(refreshTokens).revokeAllStrict(7L);
    }

    @Test
    void orphanedStaffAccountWithOtherWorkspaceMembershipStaysOpenAndBecomesIndependent() {
        Instant now = Instant.parse("2026-12-22T12:00:00Z");
        UserAccount staff = UserAccount.builder().id(8L).username("staff8").role("VIEWER")
                .managedByWorkspaceId(20L).build();
        when(userRepository.findByIdForUpdate(8L)).thenReturn(Optional.of(staff));
        when(jdbc.queryForList(contains("FROM workspaces"), eq(Long.class), eq(20L), eq(1L), any(), any()))
                .thenReturn(List.of(20L));
        when(jdbc.queryForObject(contains("workspace_id <> ?"), eq(Boolean.class), eq(8L), eq(20L)))
                .thenReturn(true);

        assertThat(service.deleteOrphanedStaffAccount(8L, 20L, now, 30)).isFalse();

        verify(jdbc).update(contains("managed_by_workspace_id = NULL"), eq(8L), eq(20L));
        verify(nameScrubber, never()).replaceStoredNames(anyLong(), anyString());
        verify(refreshTokens, never()).revokeAllStrict(anyLong());
    }

    @Test
    void orphanedStaffAccountIsUntouchedWhenWorkspaceWasRestoredBeforeLock() {
        Instant now = Instant.parse("2026-12-22T12:00:00Z");
        UserAccount staff = UserAccount.builder().id(9L).username("staff9").role("VIEWER")
                .managedByWorkspaceId(20L).build();
        when(userRepository.findByIdForUpdate(9L)).thenReturn(Optional.of(staff));
        when(jdbc.queryForList(contains("FROM workspaces"), eq(Long.class), eq(20L), eq(1L), any(), any()))
                .thenReturn(List.of());

        assertThat(service.deleteOrphanedStaffAccount(9L, 20L, now, 30)).isFalse();

        verify(nameScrubber, never()).replaceStoredNames(anyLong(), anyString());
        verify(refreshTokens, never()).revokeAllStrict(anyLong());
    }

    @Test
    void passwordConfirmedDeletionRejectsWithoutFailureCountWhenHashChangedDuringBcrypt() {
        UserAccount user = UserAccount.builder().id(3L).username("alice").email("alice@example.test")
                .password("old-hash").role("VIEWER").activatedAt(Instant.now()).build();
        UserAccount resetUser = UserAccount.builder().id(3L).username("alice").email("alice@example.test")
                .password("new-hash").role("VIEWER").activatedAt(Instant.now()).build();
        when(userRepository.findById(3L)).thenReturn(Optional.of(user));
        when(authService.verifyCurrentPassword(user, "old-pass")).thenReturn(true);
        when(passwordLock.lockAndVerifyHash(3L, "old-hash"))
                .thenReturn(new CheckResult(Status.PASSWORD_CHANGED, resetUser));

        assertThatThrownBy(() -> service.requestDeletion(3L, "old-pass", "203.0.113.5"))
                .isInstanceOf(UnauthorizedException.class)
                .hasFieldOrPropertyWithValue("errorCode", "INVALID_CREDENTIALS");

        var order = inOrder(defaultWorkspace, passwordLock);
        order.verify(defaultWorkspace).lockDefaultWorkspace();
        order.verify(passwordLock).lockAndVerifyHash(3L, "old-hash");
        verify(loginLimiter, never()).recordFailure(any(), any());
        verify(nameScrubber, never()).replaceStoredNames(anyLong(), anyString());
        verify(refreshTokens, never()).revokeAllStrict(anyLong());
    }

    private record WsRow(long id, String slug, String name, String role) {
    }

    @SuppressWarnings("unchecked")
    private void stubWorkspaces(long userId, List<WsRow> rows) {
        when(jdbc.query(contains("FOR UPDATE OF w"), any(RowMapper.class), eq(userId)))
                .thenAnswer(inv -> {
                    RowMapper<?> mapper = inv.getArgument(1);
                    return rows.stream().map(r -> {
                        try {
                            ResultSet rs = mock(ResultSet.class);
                            when(rs.getLong("id")).thenReturn(r.id());
                            when(rs.getString("slug")).thenReturn(r.slug());
                            when(rs.getString("name")).thenReturn(r.name());
                            when(rs.getString("role")).thenReturn(r.role());
                            return mapper.mapRow(rs, 0);
                        } catch (Exception ex) {
                            throw new RuntimeException(ex);
                        }
                    }).toList();
                });
    }
}
