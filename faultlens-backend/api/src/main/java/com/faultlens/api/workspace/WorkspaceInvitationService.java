package com.faultlens.api.workspace;

import com.faultlens.api.account.AuthRateLimiter;
import com.faultlens.api.account.AuthTokenService;
import com.faultlens.api.account.EmailPolicy;
import com.faultlens.api.account.LocalePolicy;
import com.faultlens.api.dto.InvitationDtos.CreateInvitationRequest;
import com.faultlens.api.dto.InvitationDtos.InvitationResponse;
import com.faultlens.api.dto.WorkspaceMemberDtos.ProjectRoleAssignment;
import com.faultlens.api.mail.AccountMailer;
import com.faultlens.api.model.UserAccount;
import com.faultlens.api.quota.QuotaService;
import com.faultlens.api.repository.UserAccountRepository;
import com.faultlens.api.workspace.WorkspaceCatalog.WorkspaceRow;
import com.faultlens.common.exception.ConflictException;
import com.faultlens.common.exception.ResourceNotFoundException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.function.Predicate;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * What the owners and admins of a workspace do with its invitations (P11 / 19); using one is
 * {@link InvitationAcceptanceService}.
 *
 * <p>An address has at most one open invitation per workspace ({@code 409 INVITATION_EXISTS}); one that
 * has expired gives way to a new one. Members are not invited ({@code 409 ALREADY_MEMBER}; the managers
 * see their addresses anyway), and nothing else about the account of an address is told: an invitation
 * of an unknown, unverified or managed account looks like any other.
 *
 * <p>The token is mailed after commit and is in no answer and no log. Sending an invitation again
 * replaces its token and makes the sender its inviter.
 *
 * <p>Every write holds the workspace's row lock and checks the rules again under it. It takes no other
 * lock that anybody holds while waiting for a workspace (see ADR 0005).
 */
@Service
@RequiredArgsConstructor
public class WorkspaceInvitationService {
    static final Duration TTL = Duration.ofDays(7);

    private final WorkspaceCatalog catalog;
    private final WorkspaceMembers members;
    private final WorkspaceInvitations invitations;
    private final WorkspaceAccessPolicy policy;
    private final ProjectRoleAssignments projectRoleRules;
    private final UserAccountRepository users;
    private final AuthRateLimiter rateLimiter;
    private final AccountMailer mailer;
    private final TransactionTemplate transaction;
    private final QuotaService quota;

    /** The open invitations of the workspace, with those that expired or lost their inviter. */
    public List<InvitationResponse> list(long actorId, long workspaceId) {
        policy.requireWorkspaceManager(actorId, workspaceId);
        return invitations.listOpen(workspaceId).stream().map(this::toResponse).toList();
    }

    /** Invites an address and mails it the link. */
    public InvitationResponse create(long actorId, long workspaceId, CreateInvitationRequest request) {
        policy.requireWorkspaceManager(actorId, workspaceId);
        requireMail();
        String email = EmailPolicy.normalizeRequired(request.email());
        WorkspaceRole role = WorkspaceRole.valueOf(request.role());
        String requestedLocale = LocalePolicy.normalizeOptional(request.locale());
        List<ProjectRoleAssignment> projectRoles = ProjectRoleAssignments.distinct(request.projectRoles());
        // Asked before as well, so that a request that cannot succeed does not use up the limits.
        requireInvitable(workspaceId, email, projectRoles);
        quota.requireRoomForInvitation(workspaceId);
        rateLimiter.checkInvitationMail(workspaceId, email);
        return transaction.execute(status -> {
            WorkspaceRow workspace = lockWorkspace(workspaceId);
            policy.requireWorkspaceManager(actorId, workspaceId);
            requireInvitable(workspaceId, email, projectRoles);
            quota.requireRoomForInvitation(workspaceId);
            invitations.findOpenByEmail(workspaceId, email).ifPresent(expired -> invitations.revoke(expired.id()));

            UserAccount inviter = inviter(actorId);
            String locale = requestedLocale == null ? inviter.getLocale() : requestedLocale;
            String token = AuthTokenService.newRawToken();
            long id = invitations.insert(workspaceId, email, role, projectRoles, locale, token, actorId, newExpiry());
            mailer.sendInvitation(email, workspace.name(), inviter.getUsername(), token, locale);
            return toResponse(requireOpen(workspaceId, id));
        });
    }

    /** Mails an open invitation again with a new token and seven new days; the earlier link stops working. */
    public InvitationResponse resend(long actorId, long workspaceId, long invitationId) {
        policy.requireWorkspaceManager(actorId, workspaceId);
        requireMail();
        Invitation open = requireOpen(workspaceId, invitationId);
        String email = open.email();
        requireNoMember(workspaceId, email);
        requireRoomIfExpired(workspaceId, open);
        rateLimiter.checkInvitationMail(workspaceId, email);
        return transaction.execute(status -> {
            WorkspaceRow workspace = lockWorkspace(workspaceId);
            policy.requireWorkspaceManager(actorId, workspaceId);
            Invitation invitation = requireOpen(workspaceId, invitationId);
            requireNoMember(workspaceId, email);
            requireRoomIfExpired(workspaceId, invitation);

            String token = AuthTokenService.newRawToken();
            invitations.renew(invitationId, token, actorId, newExpiry());
            mailer.sendInvitation(email, workspace.name(), inviter(actorId).getUsername(), token, invitation.locale());
            return toResponse(requireOpen(workspaceId, invitationId));
        });
    }

    /** Takes an open invitation back; its link stops working and the address can be invited again. */
    public void revoke(long actorId, long workspaceId, long invitationId) {
        policy.requireWorkspaceManager(actorId, workspaceId);
        transaction.executeWithoutResult(status -> {
            lockWorkspace(workspaceId);
            policy.requireWorkspaceManager(actorId, workspaceId);
            invitations.revoke(requireOpen(workspaceId, invitationId).id());
        });
    }

    /** An expired invitation does not count against the limit; renewed, it reserves a place again. */
    private void requireRoomIfExpired(long workspaceId, Invitation invitation) {
        if (invitation.isExpired(Instant.now())) {
            quota.requireRoomForInvitation(workspaceId);
        }
    }

    private void requireMail() {
        if (!mailer.isConfigured()) {
            throw new ConflictException("Invitations are sent by e-mail, and no mail server is configured",
                    "MAIL_NOT_CONFIGURED");
        }
    }

    private void requireInvitable(long workspaceId, String email, List<ProjectRoleAssignment> projectRoles) {
        projectRoleRules.requireLive(workspaceId, projectRoles);
        requireNoMember(workspaceId, email);
        Instant now = Instant.now();
        if (invitations.findOpenByEmail(workspaceId, email).filter(Predicate.not(open -> open.isExpired(now))).isPresent()) {
            throw new ConflictException("The address already has an open invitation; send it again or revoke it",
                    "INVITATION_EXISTS");
        }
    }

    private void requireNoMember(long workspaceId, String email) {
        if (members.hasMemberWithEmail(workspaceId, email)) {
            throw new ConflictException("A member of the workspace already has this address", "ALREADY_MEMBER");
        }
    }

    /** The same answer for unknown ids, closed invitations and those of another workspace. */
    private Invitation requireOpen(long workspaceId, long invitationId) {
        return invitations.findOpen(workspaceId, invitationId)
                .orElseThrow(() -> new ResourceNotFoundException("Invitation not found", "INVITATION_NOT_FOUND"));
    }

    private WorkspaceRow lockWorkspace(long workspaceId) {
        return catalog.lockWorkspace(workspaceId).orElseThrow(WorkspaceAccessPolicy::workspaceNotFound);
    }

    private UserAccount inviter(long actorId) {
        return users.findById(actorId).orElseThrow(WorkspaceAccessPolicy::workspaceNotFound);
    }

    private static Instant newExpiry() {
        return Instant.now().plus(TTL);
    }

    private InvitationResponse toResponse(Invitation invitation) {
        return new InvitationResponse(invitation.id(), invitation.email(), invitation.role(),
                projectRoleRules.live(invitation.workspaceId(), invitation.projectRoles()), invitation.locale(),
                invitation.status(Instant.now()), invitation.inviterUsername(), invitation.createdAt(),
                invitation.expiresAt());
    }
}
