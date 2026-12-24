package com.faultlens.api.workspace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faultlens.api.account.AccountCreator.NewAccount;
import com.faultlens.api.account.AccountDeletionService;
import com.faultlens.api.account.AuthRateLimiter;
import com.faultlens.api.account.EmailChangeService;
import com.faultlens.api.account.StaffAccounts;
import com.faultlens.api.account.TemporaryPassword;
import com.faultlens.api.dto.WorkspaceMemberDtos.CreateStaffRequest;
import com.faultlens.api.dto.WorkspaceMemberDtos.ProjectRoleAssignment;
import com.faultlens.api.dto.WorkspaceMemberDtos.UpdateMemberRequest;
import com.faultlens.api.dto.WorkspaceMemberDtos.WorkspaceMemberResponse;
import com.faultlens.api.model.UserAccount;
import com.faultlens.api.quota.QuotaService;
import com.faultlens.api.repository.UserAccountRepository;
import com.faultlens.api.workspace.WorkspaceCatalog.WorkspaceRow;
import com.faultlens.api.workspace.WorkspaceMembers.Membership;
import com.faultlens.common.exception.ConflictException;
import com.faultlens.common.exception.FaultLensException;
import com.faultlens.common.exception.ForbiddenException;
import com.faultlens.common.exception.ResourceNotFoundException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class WorkspaceMemberServiceTest {
    private static final long WS = 10L;
    private static final long OWNER = 1L;
    private static final long ADMIN = 2L;
    private static final long MEMBER = 3L;
    private static final long STAFF = 4L;

    private WorkspaceCatalog catalog;
    private WorkspaceMembers members;
    private WorkspaceAccessPolicy policy;
    private DefaultWorkspaceMembership defaultWorkspace;
    private StaffAccounts staffAccounts;
    private EmailChangeService emailChangeService;
    private TemporaryPassword temporaryPassword;
    private AccountDeletionService accountDeletion;
    private UserAccountRepository users;
    private AuthRateLimiter rateLimiter;
    private ApplicationEventPublisher events;
    private WorkspaceMemberService service;

    @BeforeEach
    void setUp() {
        catalog = mock(WorkspaceCatalog.class);
        members = mock(WorkspaceMembers.class);
        policy = mock(WorkspaceAccessPolicy.class);
        defaultWorkspace = mock(DefaultWorkspaceMembership.class);
        staffAccounts = mock(StaffAccounts.class);
        emailChangeService = mock(EmailChangeService.class);
        temporaryPassword = mock(TemporaryPassword.class);
        accountDeletion = mock(AccountDeletionService.class);
        users = mock(UserAccountRepository.class);
        rateLimiter = mock(AuthRateLimiter.class);
        events = mock(ApplicationEventPublisher.class);
        PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any(TransactionDefinition.class))).thenAnswer(inv -> new SimpleTransactionStatus());
        service = new WorkspaceMemberService(catalog, members, policy, new ProjectRoleAssignments(members),
                defaultWorkspace, staffAccounts, emailChangeService, temporaryPassword,
                accountDeletion, users, rateLimiter, new TransactionTemplate(transactions), events,
                mock(SuperOwners.class), mock(QuotaService.class));

        when(catalog.lockWorkspace(WS)).thenReturn(Optional.of(new WorkspaceRow("acme", "Acme", WorkspaceType.COMPANY)));
        role(OWNER, WorkspaceRole.OWNER);
        role(ADMIN, WorkspaceRole.ADMIN);
        role(MEMBER, WorkspaceRole.MEMBER);
        when(members.membership(WS, OWNER)).thenReturn(Optional.of(new Membership(OWNER, WorkspaceRole.OWNER, null)));
        when(members.membership(WS, ADMIN)).thenReturn(Optional.of(new Membership(ADMIN, WorkspaceRole.ADMIN, null)));
        when(members.membership(WS, MEMBER)).thenReturn(Optional.of(new Membership(MEMBER, WorkspaceRole.MEMBER, null)));
        when(members.membership(WS, STAFF)).thenReturn(Optional.of(new Membership(STAFF, WorkspaceRole.MEMBER, WS)));
        when(members.find(eq(WS), anyLong())).thenAnswer(inv -> Optional.of(new WorkspaceMemberResponse(
                inv.getArgument(1), "someone", null, null, WorkspaceRole.MEMBER, false, false, null, List.of())));
    }

    /** The policy as the real one answers for this caller: their role, 403 for a member managing, 404 otherwise. */
    private void role(long userId, WorkspaceRole role) {
        when(policy.requireMember(userId, WS)).thenReturn(role);
        if (role == WorkspaceRole.MEMBER) {
            when(policy.requireWorkspaceManager(userId, WS)).thenThrow(new AccessDeniedException("member"));
        } else {
            when(policy.requireWorkspaceManager(userId, WS)).thenReturn(role);
        }
    }

    private static CreateStaffRequest staffRequest(List<ProjectRoleAssignment> projectRoles) {
        return new CreateStaffRequest("ayse", null, "MEMBER", projectRoles, "temporary-1");
    }

    /* ── Staff ── */

    @Test
    void staffIsMadeUnderTheWorkspaceLockAfterTheCallerIsKnownToManageIt() {
        NewAccount prepared = new NewAccount("ayse", null, "hash");
        when(staffAccounts.prepare("ayse", null, "temporary-1")).thenReturn(prepared);
        when(staffAccounts.create(prepared, WS)).thenReturn(STAFF);
        List<ProjectRoleAssignment> roles = List.of(new ProjectRoleAssignment(7L, "VIEWER"));
        when(members.liveProjects(WS, List.of(7L))).thenReturn(Set.of(7L));

        service.createStaff(ADMIN, WS, staffRequest(roles));

        var order = inOrder(policy, rateLimiter, staffAccounts, catalog, members);
        order.verify(policy).requireWorkspaceManager(ADMIN, WS);
        order.verify(rateLimiter).checkStaffCreate(WS, ADMIN);
        order.verify(staffAccounts).prepare("ayse", null, "temporary-1");
        // Registration's name locks first, then the workspace: ADR 0005 lock order.
        order.verify(staffAccounts).lockNames(prepared);
        order.verify(catalog).lockWorkspace(WS);
        order.verify(policy).requireWorkspaceManager(ADMIN, WS);
        order.verify(members).liveProjects(WS, List.of(7L));
        order.verify(staffAccounts).create(prepared, WS);
        order.verify(members).insert(WS, STAFF, WorkspaceRole.MEMBER);
        order.verify(members).replaceProjectRoles(WS, STAFF, roles);
        verify(emailChangeService, never()).trySendInitialConfirmation(anyLong(), anyLong(), any(), any(), any());

        NewAccount withEmail = new NewAccount("ayse", "ayse@corp.test", "hash");
        when(staffAccounts.prepare("ayse", "ayse@corp.test", "temporary-1")).thenReturn(withEmail);
        when(staffAccounts.create(withEmail, WS)).thenReturn(STAFF);
        when(users.findById(ADMIN)).thenReturn(Optional.of(UserAccount.builder().id(ADMIN).locale("en").build()));
        service.createStaff(ADMIN, WS, new CreateStaffRequest("ayse", "ayse@corp.test", "MEMBER", roles, "temporary-1"));
        verify(emailChangeService).trySendInitialConfirmation(WS, STAFF, "ayse", "ayse@corp.test", "en");
    }

    @Test
    void aStrangerOrAMemberSpendsNoBudgetAndMakesNothing() {
        when(policy.requireWorkspaceManager(99L, WS)).thenThrow(WorkspaceAccessPolicy.workspaceNotFound());

        assertThatThrownBy(() -> service.createStaff(99L, WS, staffRequest(List.of())))
                .isInstanceOf(ResourceNotFoundException.class).extracting("errorCode").isEqualTo("WORKSPACE_NOT_FOUND");
        assertThatThrownBy(() -> service.createStaff(MEMBER, WS, staffRequest(List.of())))
                .isInstanceOf(AccessDeniedException.class);
        verify(rateLimiter, never()).checkStaffCreate(anyLong(), anyLong());
        verify(staffAccounts, never()).prepare(any(), any(), any());
    }

    @Test
    void staffIsOnlyMadeInCompanyWorkspaces() {
        when(catalog.lockWorkspace(WS)).thenReturn(Optional.of(new WorkspaceRow("me", "Me", WorkspaceType.PERSONAL)));

        assertThatThrownBy(() -> service.createStaff(OWNER, WS, staffRequest(List.of())))
                .isInstanceOf(ConflictException.class).extracting("errorCode").isEqualTo("COMPANY_WORKSPACE_REQUIRED");
        verify(staffAccounts, never()).create(any(), anyLong());
    }

    @Test
    void projectsMustBeLiveProjectsOfTheWorkspaceAndNamedOnce() {
        when(members.liveProjects(WS, List.of(7L, 8L))).thenReturn(Set.of(7L));
        assertThatThrownBy(() -> service.createStaff(OWNER, WS, staffRequest(List.of(
                new ProjectRoleAssignment(7L, "VIEWER"), new ProjectRoleAssignment(8L, "EDITOR")))))
                .isInstanceOf(ResourceNotFoundException.class).extracting("errorCode").isEqualTo("PROJECT_NOT_FOUND");

        assertThatThrownBy(() -> service.createStaff(OWNER, WS, staffRequest(List.of(
                new ProjectRoleAssignment(7L, "VIEWER"), new ProjectRoleAssignment(7L, "EDITOR")))))
                .isInstanceOf(FaultLensException.class).extracting("errorCode").isEqualTo("DUPLICATE_PROJECT");
        verify(staffAccounts, never()).create(any(), anyLong());
    }

    /* ── Password reset ── */

    @Test
    void aResetTakesTheLocksOfAnAccountChangeAndAppliesTheTemporaryPassword() {
        UserAccount account = UserAccount.builder().id(STAFF).username("staff").build();
        when(users.findByIdForUpdate(STAFF)).thenReturn(Optional.of(account));
        when(temporaryPassword.hash("temporary-1")).thenReturn("hash");

        service.resetPassword(ADMIN, WS, STAFF, "temporary-1");

        var order = inOrder(policy, rateLimiter, temporaryPassword, defaultWorkspace, users, catalog, members);
        order.verify(policy).requireWorkspaceManager(ADMIN, WS);
        order.verify(rateLimiter).checkMemberPasswordReset(WS, ADMIN);
        order.verify(temporaryPassword).hash("temporary-1");
        order.verify(defaultWorkspace).lockDefaultWorkspace();
        order.verify(users).findByIdForUpdate(STAFF);
        order.verify(catalog).lockWorkspace(WS);
        order.verify(members).membership(WS, STAFF);
        order.verify(temporaryPassword).apply(account, "hash");
    }

    @Test
    void onlyAccountsThisWorkspaceManagesAreReset() {
        when(users.findByIdForUpdate(MEMBER)).thenReturn(Optional.of(UserAccount.builder().id(MEMBER).build()));
        when(users.findByIdForUpdate(5L)).thenReturn(Optional.of(UserAccount.builder().id(5L).build()));
        when(members.membership(WS, 5L)).thenReturn(Optional.of(new Membership(5L, WorkspaceRole.MEMBER, 77L)));

        for (long target : List.of(MEMBER, 5L)) {
            assertThatThrownBy(() -> service.resetPassword(ADMIN, WS, target, "temporary-1"))
                    .isInstanceOf(ForbiddenException.class).extracting("errorCode").isEqualTo("NOT_MANAGED");
        }
        verify(temporaryPassword, never()).apply(any(), any());
    }

    @Test
    void anAdminCannotResetAManagedOwnerAndNobodyResetsAStranger() {
        when(members.membership(WS, OWNER)).thenReturn(Optional.of(new Membership(OWNER, WorkspaceRole.OWNER, WS)));
        when(users.findByIdForUpdate(OWNER)).thenReturn(Optional.of(UserAccount.builder().id(OWNER).build()));
        assertThatThrownBy(() -> service.resetPassword(ADMIN, WS, OWNER, "temporary-1"))
                .isInstanceOf(ForbiddenException.class).extracting("errorCode").isEqualTo("OWNER_PROTECTED");

        when(users.findByIdForUpdate(42L)).thenReturn(Optional.of(UserAccount.builder().id(42L).build()));
        assertThatThrownBy(() -> service.resetPassword(ADMIN, WS, 42L, "temporary-1"))
                .isInstanceOf(ResourceNotFoundException.class).extracting("errorCode").isEqualTo("MEMBER_NOT_FOUND");
        assertThatThrownBy(() -> service.resetPassword(ADMIN, WS, 43L, "temporary-1"))
                .isInstanceOf(ResourceNotFoundException.class).extracting("errorCode").isEqualTo("MEMBER_NOT_FOUND");
        verify(temporaryPassword, never()).apply(any(), any());
    }

    /* ── Role changes ── */

    @Test
    void roleChangesAreCheckedUnderTheLockAndAnnounced() {
        service.update(ADMIN, WS, MEMBER, new UpdateMemberRequest("ADMIN", null));

        var order = inOrder(catalog, policy, members, events);
        order.verify(catalog).lockWorkspace(WS);
        order.verify(policy).requireWorkspaceManager(ADMIN, WS);
        order.verify(members).setRole(WS, MEMBER, WorkspaceRole.ADMIN);
        order.verify(events).publishEvent(new MembershipChangedEvent(MEMBER));
        verify(members, never()).replaceProjectRoles(anyLong(), anyLong(), anyList());
    }

    @Test
    void theOwnerIsProtectedAndTheLastOwnerStays() {
        assertThatThrownBy(() -> service.update(ADMIN, WS, OWNER, new UpdateMemberRequest("MEMBER", null)))
                .isInstanceOf(ForbiddenException.class).extracting("errorCode").isEqualTo("OWNER_PROTECTED");
        assertThatThrownBy(() -> service.update(OWNER, WS, OWNER, new UpdateMemberRequest("ADMIN", null)))
                .isInstanceOf(ConflictException.class).extracting("errorCode").isEqualTo("LAST_OWNER");

        when(members.hasOtherOwner(WS, OWNER)).thenReturn(true);
        service.update(OWNER, WS, OWNER, new UpdateMemberRequest("ADMIN", null));
        verify(members).setRole(WS, OWNER, WorkspaceRole.ADMIN);
    }

    @Test
    void onlyAnOwnerActsOnAnotherAdmin() {
        long otherAdmin = 6L;
        role(otherAdmin, WorkspaceRole.ADMIN);
        when(members.membership(WS, otherAdmin)).thenReturn(Optional.of(new Membership(otherAdmin, WorkspaceRole.ADMIN, WS)));
        when(users.findByIdForUpdate(otherAdmin)).thenReturn(Optional.of(UserAccount.builder().id(otherAdmin).build()));

        assertThatThrownBy(() -> service.update(ADMIN, WS, otherAdmin, new UpdateMemberRequest("MEMBER", null)))
                .isInstanceOf(ForbiddenException.class).extracting("errorCode").isEqualTo("ADMIN_PROTECTED");
        assertThatThrownBy(() -> service.remove(ADMIN, WS, otherAdmin))
                .isInstanceOf(ForbiddenException.class).extracting("errorCode").isEqualTo("ADMIN_PROTECTED");
        assertThatThrownBy(() -> service.resetPassword(ADMIN, WS, otherAdmin, "temporary-1"))
                .isInstanceOf(ForbiddenException.class).extracting("errorCode").isEqualTo("ADMIN_PROTECTED");
        verify(members, never()).setRole(anyLong(), anyLong(), any());
        verify(temporaryPassword, never()).apply(any(), any());

        // An admin may step down; the owner acts on any admin.
        service.update(ADMIN, WS, ADMIN, new UpdateMemberRequest("MEMBER", null));
        verify(members).setRole(WS, ADMIN, WorkspaceRole.MEMBER);
        service.update(OWNER, WS, otherAdmin, new UpdateMemberRequest("MEMBER", null));
        verify(members).setRole(WS, otherAdmin, WorkspaceRole.MEMBER);
    }

    @Test
    void anEmptyChangeIsRefused() {
        assertThatThrownBy(() -> service.update(ADMIN, WS, MEMBER, new UpdateMemberRequest(null, null)))
                .isInstanceOf(FaultLensException.class).extracting("errorCode").isEqualTo("EMPTY_UPDATE");
    }

    /* ── Removal ── */

    @Test
    void removingAManagedAccountClosesItWithTheRulesCheckedUnderItsLocks() {
        when(members.managingWorkspace(STAFF)).thenReturn(Optional.of(WS));
        when(accountDeletion.deleteManagedAccount(eq(STAFF), eq(WS), any())).thenAnswer(inv -> {
            ((Runnable) inv.getArgument(2)).run();
            return true;
        });

        service.remove(ADMIN, WS, STAFF);

        verify(accountDeletion).deleteManagedAccount(eq(STAFF), eq(WS), any());
        verify(members).membership(WS, STAFF);
        verify(members, never()).remove(anyLong(), anyLong());
    }

    @Test
    void removingAnInvitedMemberOnlyEndsTheMembership() {
        service.remove(ADMIN, WS, MEMBER);

        var order = inOrder(catalog, members, events);
        order.verify(catalog).lockWorkspace(WS);
        order.verify(members).remove(WS, MEMBER);
        order.verify(events).publishEvent(new MembershipChangedEvent(MEMBER));
        verify(accountDeletion, never()).deleteManagedAccount(anyLong(), anyLong(), any());
    }

    @Test
    void anAccountThatTurnsOutManagedUnderTheLockIsClosedOnTheSecondTry() {
        when(members.managingWorkspace(STAFF)).thenReturn(Optional.empty(), Optional.of(WS));
        when(accountDeletion.deleteManagedAccount(eq(STAFF), eq(WS), any())).thenReturn(true);

        service.remove(ADMIN, WS, STAFF);

        verify(members, never()).remove(anyLong(), anyLong());
        verify(accountDeletion).deleteManagedAccount(eq(STAFF), eq(WS), any());
    }

    @Test
    void removalRules() {
        assertThatThrownBy(() -> service.remove(MEMBER, WS, ADMIN)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.remove(ADMIN, WS, OWNER))
                .isInstanceOf(ForbiddenException.class).extracting("errorCode").isEqualTo("OWNER_PROTECTED");
        assertThatThrownBy(() -> service.remove(OWNER, WS, OWNER))
                .isInstanceOf(ConflictException.class).extracting("errorCode").isEqualTo("LAST_OWNER");
        assertThatThrownBy(() -> service.remove(ADMIN, WS, 42L))
                .isInstanceOf(ResourceNotFoundException.class).extracting("errorCode").isEqualTo("MEMBER_NOT_FOUND");

        role(STAFF, WorkspaceRole.MEMBER);
        assertThatThrownBy(() -> service.remove(STAFF, WS, STAFF))
                .isInstanceOf(ForbiddenException.class).extracting("errorCode").isEqualTo("ACCOUNT_MANAGED");
        verify(members, never()).remove(anyLong(), anyLong());

        // A member may leave.
        service.remove(MEMBER, WS, MEMBER);
        verify(members).remove(WS, MEMBER);
    }

    /* ── Transfer ── */

    @Test
    void theOwnerHandsOverAndBecomesAnAdminInOneTransaction() {
        UserAccount account = UserAccount.builder().id(MEMBER).build();
        when(users.findByIdForUpdate(MEMBER)).thenReturn(Optional.of(account));

        service.transferOwnership(OWNER, WS, MEMBER);

        // The lock order of an account change (ADR 0005): default workspace, the account, the workspace.
        var order = inOrder(defaultWorkspace, users, catalog, policy, members, events);
        order.verify(defaultWorkspace).lockDefaultWorkspace();
        order.verify(users).findByIdForUpdate(MEMBER);
        order.verify(catalog).lockWorkspace(WS);
        order.verify(policy).requireMember(OWNER, WS);
        order.verify(members).membership(WS, MEMBER);
        order.verify(members).setRole(WS, MEMBER, WorkspaceRole.OWNER);
        order.verify(members).setRole(WS, OWNER, WorkspaceRole.ADMIN);
        ArgumentCaptor<Object> announced = ArgumentCaptor.forClass(Object.class);
        verify(events, org.mockito.Mockito.times(2)).publishEvent(announced.capture());
        assertThat(announced.getAllValues()).containsExactly(new MembershipChangedEvent(MEMBER),
                new MembershipChangedEvent(OWNER));
        verify(users, never()).saveAndFlush(any());
    }

    @Test
    void aStaffAccountThatBecomesOwnerIsNoLongerManaged() {
        UserAccount account = UserAccount.builder().id(STAFF).managedByWorkspaceId(WS).mustChangePassword(true).build();
        when(users.findByIdForUpdate(STAFF)).thenReturn(Optional.of(account));

        service.transferOwnership(OWNER, WS, STAFF);

        verify(members).setRole(WS, STAFF, WorkspaceRole.OWNER);
        verify(users).saveAndFlush(account);
        assertThat(account.getManagedByWorkspaceId()).isNull();
        assertThat(account.isMustChangePassword()).isTrue();
    }

    @Test
    void anAccountAnotherWorkspaceManagesCannotBecomeOwner() {
        when(users.findByIdForUpdate(5L)).thenReturn(Optional.of(UserAccount.builder().id(5L).managedByWorkspaceId(77L).build()));
        when(members.membership(WS, 5L)).thenReturn(Optional.of(new Membership(5L, WorkspaceRole.MEMBER, 77L)));

        assertThatThrownBy(() -> service.transferOwnership(OWNER, WS, 5L))
                .isInstanceOf(ConflictException.class).extracting("errorCode").isEqualTo("ACCOUNT_MANAGED");
        verify(members, never()).setRole(anyLong(), anyLong(), any());
        verify(users, never()).saveAndFlush(any());
    }

    @Test
    void onlyTheOwnerHandsOverToAnotherMember() {
        assertThatThrownBy(() -> service.transferOwnership(ADMIN, WS, MEMBER)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.transferOwnership(OWNER, WS, OWNER))
                .isInstanceOf(FaultLensException.class).extracting("errorCode").isEqualTo("CANNOT_TRANSFER_TO_SELF");
        assertThatThrownBy(() -> service.transferOwnership(OWNER, WS, 42L))
                .isInstanceOf(ResourceNotFoundException.class).extracting("errorCode").isEqualTo("MEMBER_NOT_FOUND");

        // Handed over by a concurrent request while this one waited for the lock.
        when(users.findByIdForUpdate(MEMBER)).thenReturn(Optional.of(UserAccount.builder().id(MEMBER).build()));
        when(policy.requireMember(OWNER, WS)).thenReturn(WorkspaceRole.OWNER, WorkspaceRole.ADMIN);
        assertThatThrownBy(() -> service.transferOwnership(OWNER, WS, MEMBER)).isInstanceOf(AccessDeniedException.class);
        verify(members, never()).setRole(anyLong(), anyLong(), any());
    }
}
