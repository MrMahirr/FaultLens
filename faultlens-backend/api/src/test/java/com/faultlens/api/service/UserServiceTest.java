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

import com.faultlens.api.dto.UserDtos.CreateUserRequest;
import com.faultlens.api.model.UserAccount;
import com.faultlens.api.repository.UserAccountRepository;
import com.faultlens.api.security.RefreshTokenStore;
import com.faultlens.api.security.Roles;
import com.faultlens.common.exception.ConflictException;
import com.faultlens.common.exception.FaultLensException;
import com.faultlens.api.workspace.DefaultWorkspaceMembership;
import com.faultlens.api.workspace.MembershipService;
import com.faultlens.common.tenant.TenantContext;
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
    private AccountGroupLocks groupLocks;
    private MembershipService memberships;

    @BeforeEach
    void setUp() {
        repository = mock(UserAccountRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        when(encoder.encode(any())).thenAnswer(inv -> "hashed:" + inv.getArgument(0));
        when(repository.save(any(UserAccount.class))).thenAnswer(inv -> inv.getArgument(0));
        when(repository.saveAndFlush(any(UserAccount.class))).thenAnswer(inv -> {
            UserAccount user = inv.getArgument(0);
            user.setId(9L);
            return user;
        });
        refreshTokens = mock(RefreshTokenStore.class);
        workspaceMembership = mock(DefaultWorkspaceMembership.class);
        groupLocks = mock(AccountGroupLocks.class);
        memberships = mock(MembershipService.class);
        service = new UserService(repository, encoder, refreshTokens, workspaceMembership, groupLocks, memberships);
    }

    private static UserAccount user(long id, String username, String role) {
        return UserAccount.builder().id(id).username(username).role(role).password("x").build();
    }

    @Test
    void createsAccountsThatMustChangeTheirPassword() {
        var created = service.create(new CreateUserRequest(" ayse ", " ", "VIEWER", "initial-pass"), 1L);

        assertThat(created.username()).isEqualTo("ayse");
        assertThat(created.email()).isNull();
        assertThat(created.role()).isEqualTo("VIEWER");
        assertThat(created.mustChangePassword()).isTrue();
        assertThat(created.createdAt()).isNotNull();
    }

    @Test
    void rejectsTakenUsernames() {
        when(repository.findByUsername("admin")).thenReturn(Optional.of(user(1, "admin", "ADMIN")));

        assertThatThrownBy(() -> service.create(new CreateUserRequest("admin", null, "EDITOR", "initial-pass"), 1L))
                .isInstanceOf(ConflictException.class);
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
        when(repository.findById(1L)).thenReturn(Optional.of(user(1, "root", "ADMIN")));
        when(repository.countByRole("ADMIN")).thenReturn(1L);

        assertThatThrownBy(() -> service.changeRole(1L, "EDITOR", 2L))
                .isInstanceOf(FaultLensException.class).extracting("errorCode").isEqualTo("LAST_ADMIN");
        assertThatThrownBy(() -> service.delete(1L, 2L))
                .isInstanceOf(FaultLensException.class).extracting("errorCode").isEqualTo("LAST_ADMIN");
        verify(repository, never()).delete(any());
    }

    @Test
    void rejectsRoleChangesAndDeletesWhenActingAdminIsStale() {
        doThrow(new AccessDeniedException("The acting user is no longer an admin"))
                .when(workspaceMembership).lockAndVerifyActingAdmin(2L);

        assertThatThrownBy(() -> service.changeRole(1L, "EDITOR", 2L))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.delete(1L, 2L))
                .isInstanceOf(AccessDeniedException.class);

        verify(repository, never()).findById(1L);
        verify(repository, never()).countByRole(Roles.ADMIN);
        verify(repository, never()).delete(any());
    }

    @Test
    void adminsCannotDeleteOrReRoleThemselves() {
        when(repository.findById(1L)).thenReturn(Optional.of(user(1, "root", "ADMIN")));
        when(repository.countByRole("ADMIN")).thenReturn(3L);

        assertThatThrownBy(() -> service.delete(1L, 1L))
                .extracting("errorCode").isEqualTo("CANNOT_DELETE_SELF");
        assertThatThrownBy(() -> service.changeRole(1L, "VIEWER", 1L))
                .extracting("errorCode").isEqualTo("CANNOT_CHANGE_OWN_ROLE");
    }

    @Test
    void demotesAnAdminWhenAnotherRemainsAndRejectsUnknownRoles() {
        when(repository.findById(2L)).thenReturn(Optional.of(user(2, "mehmet", "ADMIN")));
        when(repository.countByRole("ADMIN")).thenReturn(2L);

        assertThat(service.changeRole(2L, "EDITOR", 1L).role()).isEqualTo("EDITOR");
        assertThatThrownBy(() -> service.changeRole(2L, "OWNER", 1L))
                .extracting("errorCode").isEqualTo("INVALID_ROLE");
    }

    @Test
    void locksTheGroupsOfAnAccountBeforeDeletingIt() {
        UserAccount stored = user(3, "ali", "EDITOR");
        when(repository.findById(3L)).thenReturn(Optional.of(stored));
        org.mockito.Mockito.doAnswer(inv -> {
            assertThat(TenantContext.current()).isNull();
            return null;
        }).when(workspaceMembership).remove(3L, 1L);
        org.mockito.Mockito.doAnswer(inv -> {
            assertThat(TenantContext.current()).isNull();
            return null;
        }).when(repository).delete(stored);
        org.mockito.Mockito.doAnswer(inv -> {
            assertThat(TenantContext.current()).isNull();
            return null;
        }).when(refreshTokens).revokeAll(3L);

        service.delete(3L, 1L);

        var inOrder = inOrder(groupLocks, repository);
        inOrder.verify(groupLocks).lockGroupsOf(3L);
        inOrder.verify(repository).delete(stored);
        verify(refreshTokens).revokeAll(3L);
    }

    @Test
    void resetPasswordForcesAChangeAtNextLogin() {
        UserAccount stored = user(3, "ali", "EDITOR");
        when(repository.findById(3L)).thenReturn(Optional.of(stored));

        assertThat(service.resetPassword(3L, "temporary-1", 1L).mustChangePassword()).isTrue();
        assertThat(stored.getPassword()).isEqualTo("hashed:temporary-1");
        verify(refreshTokens).revokeAll(3L);
    }
}
