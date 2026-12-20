package com.faultlens.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faultlens.api.account.AccountDeletionService;
import com.faultlens.api.account.AuthTokenService;
import com.faultlens.api.account.PendingEmailChange;
import com.faultlens.api.account.TemporaryPassword;
import com.faultlens.api.account.AuthTokenService.TokenType;
import com.faultlens.api.dto.UserDtos.CreateUserRequest;
import com.faultlens.api.model.UserAccount;
import com.faultlens.api.repository.UserAccountRepository;
import com.faultlens.api.security.RefreshTokenStore;
import com.faultlens.api.security.Roles;
import com.faultlens.common.exception.ConflictException;
import com.faultlens.common.exception.FaultLensException;
import com.faultlens.common.exception.ResourceNotFoundException;
import com.faultlens.api.workspace.DefaultWorkspaceMembership;
import com.faultlens.api.workspace.SuperOwners;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.dao.DataIntegrityViolationException;

class UserServiceTest {
    private UserAccountRepository repository;
    private UserService service;
    private RefreshTokenStore refreshTokens;
    private DefaultWorkspaceMembership workspaceMembership;
    private AccountDeletionService accountDeletion;
    private AuthTokenService tokenService;
    private PendingEmailChange pendingEmailChange;

    @BeforeEach
    void setUp() {
        repository = mock(UserAccountRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        when(encoder.encode(any())).thenAnswer(inv -> "hashed:" + inv.getArgument(0));
        when(repository.save(any(UserAccount.class))).thenAnswer(inv -> inv.getArgument(0));
        when(repository.saveAndFlush(any(UserAccount.class))).thenAnswer(inv -> {
            UserAccount user = inv.getArgument(0);
            if (user.getId() == null) {
                user.setId(9L);
            }
            return user;
        });
        refreshTokens = mock(RefreshTokenStore.class);
        workspaceMembership = mock(DefaultWorkspaceMembership.class);
        accountDeletion = mock(AccountDeletionService.class);
        tokenService = mock(AuthTokenService.class);
        pendingEmailChange = mock(PendingEmailChange.class);
        service = new UserService(repository, encoder, workspaceMembership, accountDeletion,
                new TemporaryPassword(repository, encoder, tokenService, pendingEmailChange, refreshTokens),
                mock(SuperOwners.class));
    }

    private static UserAccount user(long id, String username, String role) {
        return UserAccount.builder().id(id).username(username).role(role).password("x").build();
    }

    @Test
    void createsAccountsThatMustChangeTheirPassword() {
        var created = service.create(new CreateUserRequest(" Ayse.Dev ", " ", "VIEWER", "initial-pass"), 1L);

        assertThat(created.username()).isEqualTo("ayse.dev");
        assertThat(created.email()).isNull();
        assertThat(created.role()).isEqualTo("VIEWER");
        assertThat(created.mustChangePassword()).isTrue();
        assertThat(created.createdAt()).isNotNull();
    }

    @Test
    void rejectsInvalidUsernamesAndCrossColumnCollisionsOnCreate() {
        assertThatThrownBy(() -> service.create(
                new CreateUserRequest("alice@corp.com", null, "VIEWER", "initial-pass"), 1L))
                .isInstanceOf(FaultLensException.class)
                .hasFieldOrPropertyWithValue("errorCode", "INVALID_USERNAME");

        when(repository.findByUsernameIgnoreCase("alice@corp.com"))
                .thenReturn(Optional.of(user(2, "alice@corp.com", "VIEWER")));
        assertThatThrownBy(() -> service.create(
                new CreateUserRequest("mallory", "alice@corp.com", "VIEWER", "initial-pass"), 1L))
                .isInstanceOf(ConflictException.class)
                .hasFieldOrPropertyWithValue("errorCode", "EMAIL_TAKEN");

        when(repository.findByEmailIgnoreCase("legacy-email"))
                .thenReturn(Optional.of(user(3, "other", "VIEWER")));
        assertThatThrownBy(() -> service.create(
                new CreateUserRequest("legacy-email", null, "VIEWER", "initial-pass"), 1L))
                .isInstanceOf(ConflictException.class)
                .hasFieldOrPropertyWithValue("errorCode", "USERNAME_TAKEN");
    }

    @Test
    void classifiesCreateConstraintViolationsByIndexNameOnly() {
        when(repository.saveAndFlush(any(UserAccount.class))).thenThrow(new DataIntegrityViolationException(
                "duplicate key value violates unique constraint \"idx_users_username_lower\" "
                        + "Detail: Key (lower(username))=(myemail) already exists."));
        assertThatThrownBy(() -> service.create(
                new CreateUserRequest("myemail", null, "VIEWER", "initial-pass"), 1L))
                .isInstanceOf(ConflictException.class)
                .hasFieldOrPropertyWithValue("errorCode", "USERNAME_TAKEN");

        when(repository.saveAndFlush(any(UserAccount.class))).thenThrow(new DataIntegrityViolationException(
                "duplicate key value violates unique constraint \"idx_users_email_lower\""));
        assertThatThrownBy(() -> service.create(
                new CreateUserRequest("other", "a@example.com", "VIEWER", "initial-pass"), 1L))
                .isInstanceOf(ConflictException.class)
                .hasFieldOrPropertyWithValue("errorCode", "EMAIL_TAKEN");

        when(repository.saveAndFlush(any(UserAccount.class))).thenThrow(new DataIntegrityViolationException(
                "new row for relation \"users\" violates check constraint \"users_email_not_blank\""));
        assertThatThrownBy(() -> service.create(
                new CreateUserRequest("third", "b@example.com", "VIEWER", "initial-pass"), 1L))
                .isInstanceOf(DataIntegrityViolationException.class)
                .isNotInstanceOf(ConflictException.class);
    }

    @Test
    void rejectsTakenUsernames() {
        when(repository.findByUsernameIgnoreCase("alice")).thenReturn(Optional.of(user(2, "alice", "EDITOR")));

        assertThatThrownBy(() -> service.create(new CreateUserRequest("alice", null, "EDITOR", "initial-pass"), 1L))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void rejectsTakenEmails() {
        when(repository.findByEmailIgnoreCase("taken@example.com")).thenReturn(Optional.of(user(2, "bob", "VIEWER")));

        assertThatThrownBy(() -> service.create(
                new CreateUserRequest("ayse", "taken@example.com", "VIEWER", "initial-pass"), 1L))
                .isInstanceOf(ConflictException.class)
                .hasFieldOrPropertyWithValue("errorCode", "EMAIL_TAKEN");
    }

    @Test
    void doesNotMapMembershipFailuresToUsernameConflicts() {
        doThrow(new DataIntegrityViolationException("membership constraint failed"))
                .when(workspaceMembership).addNewUser(9L, "VIEWER");

        assertThatThrownBy(() -> service.create(
                new CreateUserRequest("ayse", null, "VIEWER", "initial-pass"), 1L))
                .isInstanceOf(DataIntegrityViolationException.class)
                .isNotInstanceOf(ConflictException.class);
    }

    @Test
    void neverLeavesTheSystemWithoutAnAdmin() {
        when(repository.findByIdForUpdate(1L)).thenReturn(Optional.of(user(1, "root", "ADMIN")));
        when(repository.countByRoleAndDeletedAtIsNull("ADMIN")).thenReturn(1L);

        assertThatThrownBy(() -> service.changeRole(1L, "EDITOR", 2L))
                .isInstanceOf(FaultLensException.class).extracting("errorCode").isEqualTo("LAST_ADMIN");
    }

    @Test
    void rejectsRoleChangesWhenActingAdminIsStale() {
        doThrow(new AccessDeniedException("The acting user is no longer an admin"))
                .when(workspaceMembership).lockAndVerifyActingAdmin(2L);

        assertThatThrownBy(() -> service.changeRole(1L, "EDITOR", 2L))
                .isInstanceOf(AccessDeniedException.class);

        verify(repository, never()).findByIdForUpdate(1L);
        verify(repository, never()).countByRoleAndDeletedAtIsNull(Roles.ADMIN);
    }

    @Test
    void adminsCannotReRoleThemselves() {
        when(repository.findByIdForUpdate(1L)).thenReturn(Optional.of(user(1, "root", "ADMIN")));
        when(repository.countByRoleAndDeletedAtIsNull("ADMIN")).thenReturn(3L);

        assertThatThrownBy(() -> service.changeRole(1L, "VIEWER", 1L))
                .extracting("errorCode").isEqualTo("CANNOT_CHANGE_OWN_ROLE");
    }

    @Test
    void demotesAnAdminWhenAnotherRemainsAndRejectsUnknownRoles() {
        when(repository.findByIdForUpdate(2L)).thenReturn(Optional.of(user(2, "mehmet", "ADMIN")));
        when(repository.countByRoleAndDeletedAtIsNull("ADMIN")).thenReturn(2L);

        assertThat(service.changeRole(2L, "EDITOR", 1L).role()).isEqualTo("EDITOR");
        assertThatThrownBy(() -> service.changeRole(2L, "OWNER", 1L))
                .extracting("errorCode").isEqualTo("INVALID_ROLE");
    }

    @Test
    void theRoleOfAStaffAccountOfACompanyIsNotChangedHere() {
        UserAccount staff = user(4, "staff", "VIEWER");
        staff.setManagedByWorkspaceId(77L);
        when(repository.findByIdForUpdate(4L)).thenReturn(Optional.of(staff));

        assertThatThrownBy(() -> service.changeRole(4L, "EDITOR", 1L))
                .isInstanceOf(ConflictException.class).extracting("errorCode").isEqualTo("ACCOUNT_MANAGED");
        assertThat(staff.getRole()).isEqualTo("VIEWER");
        verify(repository, never()).saveAndFlush(any());
        verify(workspaceMembership, never()).updateRole(org.mockito.ArgumentMatchers.anyLong(), any(),
                org.mockito.ArgumentMatchers.anyLong());

        // A legacy account of the default workspace keeps the bridge.
        UserAccount legacy = user(5, "legacy", "VIEWER");
        legacy.setManagedByWorkspaceId(DefaultWorkspaceMembership.DEFAULT_WORKSPACE_ID);
        when(repository.findByIdForUpdate(5L)).thenReturn(Optional.of(legacy));
        assertThat(service.changeRole(5L, "EDITOR", 1L).role()).isEqualTo("EDITOR");
        verify(workspaceMembership).updateRole(5L, "EDITOR", 1L);
    }

    @Test
    void deleteDelegatesToAccountDeletionService() {
        service.delete(3L, 1L);

        verify(accountDeletion).deleteByAdmin(3L, 1L);
        verify(repository, never()).delete(any());
    }

    @Test
    void resetPasswordForcesAChangeAtNextLogin() {
        UserAccount stored = user(3, "ali", "EDITOR");
        when(repository.findByIdForUpdate(3L)).thenReturn(Optional.of(stored));

        assertThat(service.resetPassword(3L, "temporary-1", 1L).mustChangePassword()).isTrue();
        assertThat(stored.getPassword()).isEqualTo("hashed:temporary-1");
        // Lock order: the default workspace (acting admin check), then the account's row.
        var order = inOrder(workspaceMembership, repository, tokenService, pendingEmailChange, refreshTokens);
        order.verify(workspaceMembership).lockAndVerifyActingAdmin(1L);
        order.verify(repository).findByIdForUpdate(3L);
        order.verify(repository).saveAndFlush(stored);
        order.verify(tokenService).burnOpenTokens(3L, TokenType.PASSWORD_RESET, TokenType.ACCOUNT_DELETE);
        order.verify(pendingEmailChange).discard(3L);
        order.verify(refreshTokens).revokeAllStrict(3L);
    }

    @Test
    void aDeletedAccountCanNeitherBeResetNorReRoled() {
        UserAccount deleted = user(3, "deleted-3", "VIEWER");
        deleted.setDeletedAt(java.time.Instant.now());
        when(repository.findByIdForUpdate(3L)).thenReturn(Optional.of(deleted));

        for (org.assertj.core.api.ThrowableAssert.ThrowingCallable call : java.util.List.<org.assertj.core.api.ThrowableAssert.ThrowingCallable>of(
                () -> service.resetPassword(3L, "temporary-1", 1L),
                () -> service.changeRole(3L, "EDITOR", 1L))) {
            assertThatThrownBy(call).isInstanceOf(ResourceNotFoundException.class)
                    .extracting("errorCode").isEqualTo("USER_NOT_FOUND");
        }
        verify(repository, never()).saveAndFlush(any());
        verify(refreshTokens, never()).revokeAllStrict(3L);
    }

    @Test
    void resetPasswordFailsClosedWhenSessionsCannotBeRevoked() {
        UserAccount stored = user(3, "ali", "EDITOR");
        when(repository.findByIdForUpdate(3L)).thenReturn(Optional.of(stored));
        org.mockito.Mockito.doThrow(new com.faultlens.api.exception.ServiceUnavailableException(
                "down", "SERVICE_UNAVAILABLE")).when(refreshTokens).revokeAllStrict(3L);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.resetPassword(3L, "temporary-1", 1L))
                .isInstanceOf(com.faultlens.api.exception.ServiceUnavailableException.class);
    }

    @Test
    void createNormalizesTheEmailAndRejectsNonAscii() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.create(
                new com.faultlens.api.dto.UserDtos.CreateUserRequest("newuser", "x@gma\u0130l.com", "EDITOR", "temporary-1"), 1L))
                .isInstanceOf(FaultLensException.class)
                .hasFieldOrPropertyWithValue("errorCode", "INVALID_EMAIL");
    }
}
