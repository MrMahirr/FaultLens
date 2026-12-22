package com.faultlens.api.workspace;

import com.faultlens.api.account.AccountCreator;
import com.faultlens.api.account.AccountCreator.NewAccount;
import com.faultlens.api.account.AuthRateLimiter;
import com.faultlens.api.account.EmailPolicy;
import com.faultlens.api.account.LocalePolicy;
import com.faultlens.api.dto.InvitationDtos.InvitationPreviewResponse;
import com.faultlens.api.dto.InvitationDtos.RegisterInvitedRequest;
import com.faultlens.api.dto.WorkspaceDtos.WorkspaceResponse;
import com.faultlens.api.model.UserAccount;
import com.faultlens.api.quota.QuotaService;
import com.faultlens.api.repository.UserAccountRepository;
import com.faultlens.api.service.AuthService;
import com.faultlens.api.service.AuthService.AuthSession;
import com.faultlens.common.exception.ConflictException;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * What the holder of an invitation link does with it (P11 / 19): look at it, accept it with an existing
 * account, or register with it. The managers' side is {@link WorkspaceInvitationService}.
 *
 * <p>A token that does not count is {@code 400 INVALID_TOKEN} whatever the reason (unknown, replaced,
 * revoked, used, workspace deleted, inviter no longer a manager); only one whose time is over is told
 * apart ({@code 400 TOKEN_EXPIRED}).
 *
 * <p><b>Accepting</b> needs the account whose verified address was invited: a forwarded link is worth
 * nothing to anybody else. <b>Registering</b> makes the account of that address, verified by the link
 * itself, and works while public registration is switched off; an account that already has the address
 * is never touched ({@code 409 EMAIL_TAKEN}), it signs in and accepts.
 *
 * <p><b>Locks</b> (ADR 0005). The token is looked up without a lock to learn the workspace, then read
 * again under the workspace's lock, where managers revoke and resend. Accepting locks like a change of
 * the account: its row first, and the default workspace before it only when that is the one it joins.
 * Registering locks like the creation of a staff account: the name, the address, then the workspace.
 */
@Service
@RequiredArgsConstructor
public class InvitationAcceptanceService {
    private final WorkspaceInvitations invitations;
    private final WorkspaceCatalog catalog;
    private final WorkspaceMembers members;
    private final ProjectRoleAssignments projectRoleRules;
    private final MembershipService memberships;
    private final DefaultWorkspaceMembership defaultWorkspace;
    private final UserAccountRepository users;
    private final AccountCreator accounts;
    private final AuthService authService;
    private final AuthRateLimiter rateLimiter;
    private final TransactionTemplate transaction;
    private final ApplicationEventPublisher events;
    private final QuotaService quota;

    /** Shows what the link is for, without using it. */
    public InvitationPreviewResponse preview(String token, String clientIp) {
        rateLimiter.checkInvitationIp(clientIp);
        Invitation invitation = find(token).requireUsable(Instant.now());
        return new InvitationPreviewResponse(invitation.workspaceName(), invitation.workspaceType(),
                invitation.inviterUsername(), EmailPolicy.maskLocalPart(invitation.email()), invitation.role(),
                invitation.expiresAt(), accounts.isAddressHeld(invitation.email()));
    }

    /**
     * The signed-in account joins the workspace. Accepting again (a double click) succeeds for the
     * account that accepted, while it is a member.
     *
     * @return the workspace as the new member sees it
     */
    public WorkspaceResponse accept(long userId, String token, String clientIp) {
        rateLimiter.checkInvitationIp(clientIp);
        long workspaceId = find(token).workspaceId();
        return transaction.execute(status -> {
            UserAccount account = lockAccount(userId, workspaceId);
            Invitation invitation = lockInvitation(workspaceId, token);
            boolean member = members.membership(workspaceId, userId).isPresent();
            if (!(member && invitation.wasAcceptedBy(userId))) {
                invitation.requireUsable(Instant.now());
                requireInvited(account, invitation);
                if (member) {
                    throw new ConflictException("You are already a member of this workspace", "ALREADY_MEMBER");
                }
                join(invitation, account);
            }
            return memberships.workspaceOf(userId, workspaceId).orElseThrow(Invitation::invalidToken);
        });
    }

    /** Makes the account of the invited address, which joins the workspace and is signed in. */
    public AuthSession register(RegisterInvitedRequest request, String clientIp) {
        rateLimiter.checkInvitationIp(clientIp);
        // Before BCrypt: only a link that counts is worth the work.
        Invitation invited = find(request.token()).requireUsable(Instant.now());
        String locale = LocalePolicy.normalizeOptional(request.locale());
        NewAccount newAccount = accounts.prepare(request.username(), invited.email(), request.password());
        UserAccount registered = transaction.execute(status -> {
            accounts.lockNames(newAccount);
            Instant now = Instant.now();
            Invitation invitation = lockInvitation(invited.workspaceId(), request.token()).requireUsable(now);
            UserAccount account = accounts.create(newAccount, kind -> kind
                    .emailVerifiedAt(now)
                    .locale(locale)
                    .joinedByInvitation(true));
            join(invitation, account);
            return account;
        });
        return authService.issueSession(registered);
    }

    private Invitation find(String token) {
        return invitations.findByToken(token).orElseThrow(Invitation::invalidToken);
    }

    /** The locks of an account change; the default workspace comes first, and only if it is the one joined. */
    private UserAccount lockAccount(long userId, long workspaceId) {
        if (workspaceId == DefaultWorkspaceMembership.DEFAULT_WORKSPACE_ID) {
            defaultWorkspace.lockDefaultWorkspace();
        }
        return users.findByIdForUpdate(userId)
                .filter(account -> !account.isDeleted())
                .orElseThrow(() -> new BadCredentialsException("User not found"));
    }

    /** The invitation as it is once the workspace is locked: the token may have been replaced meanwhile. */
    private Invitation lockInvitation(long workspaceId, String token) {
        catalog.lockWorkspace(workspaceId).orElseThrow(Invitation::invalidToken);
        return find(token);
    }

    private static void requireInvited(UserAccount account, Invitation invitation) {
        if (account.getManagedByWorkspaceId() != null) {
            throw new ConflictException("An account that a workspace manages cannot join another one", "ACCOUNT_MANAGED");
        }
        if (!isInvitedAddress(account.getEmail(), invitation)) {
            throw new InvitationEmailMismatchException(EmailPolicy.maskLocalPart(invitation.email()));
        }
        if (account.getEmailVerifiedAt() == null) {
            throw new ConflictException("Confirm your e-mail address first", "EMAIL_NOT_VERIFIED");
        }
    }

    /**
     * An address stored before V38 may have letters that only fold to ASCII ones in lower case (the Kelvin
     * sign to k): it is another mailbox, however equal its canonical form.
     */
    private static boolean isInvitedAddress(String email, Invitation invitation) {
        return email != null && EmailPolicy.isAscii(email) && invitation.email().equals(EmailPolicy.canonical(email));
    }

    /** Makes the membership with the projects that still exist, uses the invitation up and marks the account invited. */
    private void join(Invitation invitation, UserAccount account) {
        long workspaceId = invitation.workspaceId();
        long userId = account.getId();
        quota.requireRoomForMember(workspaceId);
        members.insert(workspaceId, userId, invitation.role());
        members.replaceProjectRoles(workspaceId, userId, projectRoleRules.live(workspaceId, invitation.projectRoles()));
        invitations.markAccepted(invitation.id(), userId);
        if (!account.isJoinedByInvitation()) {
            account.setJoinedByInvitation(true);
            users.saveAndFlush(account);
        }
        events.publishEvent(new MembershipChangedEvent(userId));
    }
}
