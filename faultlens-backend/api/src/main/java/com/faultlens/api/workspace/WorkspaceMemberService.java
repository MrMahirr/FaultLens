package com.faultlens.api.workspace;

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
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The members of a workspace and the staff accounts of a company (P11 / 18).
 *
 * <p><b>Who may do what.</b> Owners and admins list members, make staff accounts, change roles and
 * project roles, remove members and reset the passwords of staff accounts; only an owner hands the
 * workspace over. Nobody but an owner acts on an owner ({@code 403 OWNER_PROTECTED}) or on another
 * admin ({@code 403 ADMIN_PROTECTED}), the last owner cannot leave, be removed or step down
 * ({@code 409 LAST_OWNER}), and anybody may leave a workspace except a staff account, which belongs to
 * its company ({@code 403 ACCOUNT_MANAGED}). Somebody who is
 * not in the workspace is told it does not exist, and a user who is not its member is
 * {@code 404 MEMBER_NOT_FOUND} whether or not the account exists elsewhere.
 *
 * <p><b>Staff accounts</b> are made only in company workspaces, are managed by the workspace
 * ({@code users.managed_by_workspace_id}) and must change their temporary password at the first
 * sign-in. Only a workspace that manages an account may reset its password ({@code 403 NOT_MANAGED}
 * otherwise); removing such an account closes it through {@link AccountDeletionService}, removing an
 * invited member only ends the membership. Owners are never managed (the V35 rule): a transfer makes
 * the new owner's account its own, and an account another workspace manages cannot become the owner
 * ({@code 409 ACCOUNT_MANAGED}), as that workspace's managers could reset its password.
 *
 * <p><b>Super owners</b> ({@link SuperOwners}) are protected against everybody else ({@code 403
 * SUPER_OWNER_PROTECTED}): in their own workspace, as a staff account that would be closed, and always
 * when a password is reset; nobody may hand a workspace over to one. As a plain member or admin of
 * somebody else's workspace they can still be changed or removed there, which does not touch the account.
 *
 * <p><b>Locks.</b> Every change of a workspace's memberships holds the workspace's row lock, and the
 * rules are checked again once it is held, so two managers (or a transfer and a removal) take turns
 * and each sees what the other did. Changes of an account (its password, its existence, who manages
 * it: a transfer) take the locks in the order of ADR 0005: the default workspace, the account's row,
 * then its workspaces.
 *
 * <p>Roles are not cached anywhere: the next request is decided by the new role
 * ({@link MembershipService}), and open live-log sessions are re-checked
 * ({@link MembershipChangedEvent}).
 */
@Service
@RequiredArgsConstructor
public class WorkspaceMemberService {
    /** A removal finds the account managed or not; it can change between two tries only once. */
    private static final int REMOVAL_ATTEMPTS = 2;

    private final WorkspaceCatalog catalog;
    private final WorkspaceMembers members;
    private final WorkspaceAccessPolicy policy;
    private final ProjectRoleAssignments projectRoleRules;
    private final DefaultWorkspaceMembership defaultWorkspace;
    private final StaffAccounts staffAccounts;
    private final EmailChangeService emailChangeService;
    private final TemporaryPassword temporaryPassword;
    private final AccountDeletionService accountDeletion;
    private final UserAccountRepository users;
    private final AuthRateLimiter rateLimiter;
    private final TransactionTemplate transaction;
    private final ApplicationEventPublisher events;
    private final SuperOwners superOwners;
    private final QuotaService quota;

    /** Every member of the workspace, for its owners and admins. */
    public List<WorkspaceMemberResponse> list(long actorId, long workspaceId) {
        policy.requireWorkspaceManager(actorId, workspaceId);
        return members.list(workspaceId);
    }

    /** Makes a staff account of a company workspace, with its role and its projects. */
    public WorkspaceMemberResponse createStaff(long actorId, long workspaceId, CreateStaffRequest request) {
        policy.requireWorkspaceManager(actorId, workspaceId);
        WorkspaceRole role = WorkspaceRole.valueOf(request.role());
        List<ProjectRoleAssignment> projectRoles = ProjectRoleAssignments.distinct(request.projectRoles());
        rateLimiter.checkStaffCreate(workspaceId, actorId);
        NewAccount staff = staffAccounts.prepare(request.username(), request.email(), request.temporaryPassword());
        long userId = transaction.execute(status -> {
            staffAccounts.lockNames(staff);
            WorkspaceRow workspace = lockWorkspace(workspaceId);
            policy.requireWorkspaceManager(actorId, workspaceId);
            if (workspace.type() != WorkspaceType.COMPANY) {
                throw new ConflictException("Staff accounts are made in company workspaces; invite people to a "
                        + "personal one", "COMPANY_WORKSPACE_REQUIRED");
            }
            // Counted like an invitation: an open invitation has reserved its place.
            quota.requireRoomForInvitation(workspaceId);
            projectRoleRules.requireLive(workspaceId, projectRoles);
            long id = staffAccounts.create(staff, workspaceId);
            members.insert(workspaceId, id, role);
            members.replaceProjectRoles(workspaceId, id, projectRoles);
            if (staff.email() != null) {
                // A new account has no language yet: the mail is in that of the manager who made it.
                String locale = users.findById(actorId).map(UserAccount::getLocale).orElse(null);
                emailChangeService.trySendInitialConfirmation(workspaceId, id, staff.username(), staff.email(), locale);
            }
            return id;
        });
        return members.find(workspaceId, userId).orElseThrow();
    }

    /** Changes a member's workspace role and/or replaces their project roles. */
    public WorkspaceMemberResponse update(long actorId, long workspaceId, long userId, UpdateMemberRequest request) {
        if (request.role() == null && request.projectRoles() == null) {
            throw new FaultLensException("Give a role or project roles to change", "EMPTY_UPDATE");
        }
        policy.requireWorkspaceManager(actorId, workspaceId);
        List<ProjectRoleAssignment> projectRoles =
                request.projectRoles() == null ? null : ProjectRoleAssignments.distinct(request.projectRoles());
        transaction.executeWithoutResult(status -> {
            lockWorkspace(workspaceId);
            WorkspaceRole actorRole = policy.requireWorkspaceManager(actorId, workspaceId);
            Membership target = requireTarget(workspaceId, userId);
            requireMayActOn(actorId, actorRole, target);
            if (target.role() == WorkspaceRole.OWNER) {
                superOwners.requireMayActOn(actorId, userId);
            }
            if (request.role() != null) {
                WorkspaceRole role = WorkspaceRole.valueOf(request.role());
                if (target.role() == WorkspaceRole.OWNER && role != WorkspaceRole.OWNER) {
                    requireAnotherOwner(workspaceId, userId);
                }
                members.setRole(workspaceId, userId, role);
            }
            if (projectRoles != null) {
                projectRoleRules.requireLive(workspaceId, projectRoles);
                members.replaceProjectRoles(workspaceId, userId, projectRoles);
            }
            events.publishEvent(new MembershipChangedEvent(userId));
        });
        return members.find(workspaceId, userId).orElseThrow();
    }

    /**
     * Takes a member out of the workspace, or the caller leaves it. A staff account of this workspace
     * is closed with it; anybody else only loses the membership and their roles in its projects.
     */
    public void remove(long actorId, long workspaceId, long userId) {
        WorkspaceRole actorRole = policy.requireMember(actorId, workspaceId);
        if (actorId != userId && actorRole == WorkspaceRole.MEMBER) {
            throw new AccessDeniedException("Only owners and admins can remove members");
        }
        for (int attempt = 0; attempt < REMOVAL_ATTEMPTS; attempt++) {
            boolean managedHere = members.managingWorkspace(userId).filter(id -> id == workspaceId).isPresent();
            boolean done = managedHere
                    ? accountDeletion.deleteManagedAccount(userId, workspaceId,
                            () -> requireRemovable(actorId, workspaceId, userId))
                    : endMembership(actorId, workspaceId, userId);
            if (done) {
                return;
            }
        }
        throw new ConflictException("The member changed meanwhile; try again", "CONCURRENT_CHANGE");
    }

    /**
     * Gives a staff account of this workspace a new temporary password: its sessions end, a pending
     * e-mail change is dropped and it must choose a password at its next sign-in.
     */
    public void resetPassword(long actorId, long workspaceId, long userId, String newTemporaryPassword) {
        policy.requireWorkspaceManager(actorId, workspaceId);
        rateLimiter.checkMemberPasswordReset(workspaceId, actorId);
        String hash = temporaryPassword.hash(newTemporaryPassword);
        transaction.executeWithoutResult(status -> {
            // The lock order of an account change (ADR 0005): default workspace, account, its workspaces.
            UserAccount account = lockAccount(userId);
            lockWorkspace(workspaceId);
            WorkspaceRole actorRole = policy.requireWorkspaceManager(actorId, workspaceId);
            Membership target = requireTarget(workspaceId, userId);
            if (!target.managedBy(workspaceId)) {
                throw new ForbiddenException("Only accounts this workspace made can have their password reset here",
                        "NOT_MANAGED");
            }
            requireMayActOn(actorId, actorRole, target);
            superOwners.requireMayActOn(actorId, userId);
            temporaryPassword.apply(account, hash);
        });
    }

    /**
     * The owner makes another member the owner and becomes an admin, in one step. Owners are never
     * managed: the new owner's account stops being managed (its {@code must_change_password} stays), and
     * an account that another workspace manages is refused ({@code 409 ACCOUNT_MANAGED}).
     */
    public void transferOwnership(long actorId, long workspaceId, long userId) {
        requireOwner(policy.requireMember(actorId, workspaceId));
        if (actorId == userId) {
            throw new FaultLensException("You already own this workspace", "CANNOT_TRANSFER_TO_SELF");
        }
        transaction.executeWithoutResult(status -> {
            // It changes the new owner's account: the lock order of an account change (ADR 0005).
            UserAccount account = lockAccount(userId);
            lockWorkspace(workspaceId);
            requireOwner(policy.requireMember(actorId, workspaceId));
            Membership target = requireTarget(workspaceId, userId);
            superOwners.requireNotSuperOwner(userId,
                    "A super owner's account cannot be handed a workspace: they have to create their own");
            if (target.managedByWorkspaceId() != null && !target.managedBy(workspaceId)) {
                throw new ConflictException("An account another workspace manages cannot own this one",
                        "ACCOUNT_MANAGED");
            }
            members.setRole(workspaceId, userId, WorkspaceRole.OWNER);
            members.setRole(workspaceId, actorId, WorkspaceRole.ADMIN);
            if (account.getManagedByWorkspaceId() != null) {
                account.setManagedByWorkspaceId(null);
                users.saveAndFlush(account);
            }
            events.publishEvent(new MembershipChangedEvent(userId));
            events.publishEvent(new MembershipChangedEvent(actorId));
        });
    }

    /** Ends a membership that is not a staff account of the workspace; false if it turned out to be one. */
    private boolean endMembership(long actorId, long workspaceId, long userId) {
        return Boolean.TRUE.equals(transaction.execute(status -> {
            lockWorkspace(workspaceId);
            Membership target = requireRemovable(actorId, workspaceId, userId);
            if (target.managedBy(workspaceId)) {
                return false;
            }
            members.remove(workspaceId, userId);
            events.publishEvent(new MembershipChangedEvent(userId));
            return true;
        }));
    }

    /** The rules of a removal, checked while the workspace's row is locked. */
    private Membership requireRemovable(long actorId, long workspaceId, long userId) {
        WorkspaceRole actorRole = policy.requireMember(actorId, workspaceId);
        boolean leaving = actorId == userId;
        if (!leaving && actorRole == WorkspaceRole.MEMBER) {
            throw new AccessDeniedException("Only owners and admins can remove members");
        }
        Membership target = requireTarget(workspaceId, userId);
        if (leaving && target.managedBy(workspaceId)) {
            throw new ForbiddenException("A staff account cannot leave its company; an administrator of the "
                    + "workspace removes it", "ACCOUNT_MANAGED");
        }
        if (!leaving) {
            requireMayActOn(actorId, actorRole, target);
            if (target.role() == WorkspaceRole.OWNER) {
                superOwners.requireMayActOn(actorId, userId);
            }
        }
        if (target.role() == WorkspaceRole.OWNER) {
            requireAnotherOwner(workspaceId, userId);
        }
        return target;
    }

    private WorkspaceRow lockWorkspace(long workspaceId) {
        return catalog.lockWorkspace(workspaceId).orElseThrow(WorkspaceAccessPolicy::workspaceNotFound);
    }

    /** The first two locks of an account change: the default workspace, then the live account's row. */
    private UserAccount lockAccount(long userId) {
        defaultWorkspace.lockDefaultWorkspace();
        return users.findByIdForUpdate(userId)
                .filter(found -> !found.isDeleted())
                .orElseThrow(WorkspaceMemberService::memberNotFound);
    }

    private Membership requireTarget(long workspaceId, long userId) {
        return members.membership(workspaceId, userId).orElseThrow(WorkspaceMemberService::memberNotFound);
    }

    /** Only an owner changes, removes or resets an owner or another admin; an admin may change themself. */
    private static void requireMayActOn(long actorId, WorkspaceRole actorRole, Membership target) {
        if (actorRole == WorkspaceRole.OWNER) {
            return;
        }
        if (target.role() == WorkspaceRole.OWNER) {
            throw new ForbiddenException("Only an owner can change or remove an owner", "OWNER_PROTECTED");
        }
        if (target.role() == WorkspaceRole.ADMIN && target.userId() != actorId) {
            throw new ForbiddenException("Only an owner can change or remove an admin", "ADMIN_PROTECTED");
        }
    }

    private static void requireOwner(WorkspaceRole role) {
        if (role != WorkspaceRole.OWNER) {
            throw new AccessDeniedException("Only the owner can hand the workspace over");
        }
    }

    private void requireAnotherOwner(long workspaceId, long userId) {
        if (!members.hasOtherOwner(workspaceId, userId)) {
            throw new ConflictException("The workspace needs an owner: hand it over first", "LAST_OWNER");
        }
    }

    private static ResourceNotFoundException memberNotFound() {
        return new ResourceNotFoundException("Member not found", "MEMBER_NOT_FOUND");
    }
}
