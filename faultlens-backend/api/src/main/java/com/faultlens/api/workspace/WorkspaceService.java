package com.faultlens.api.workspace;

import com.faultlens.api.alarm.AlarmRulesChangedEvent;
import com.faultlens.api.dto.WorkspaceDtos.CreateWorkspaceRequest;
import com.faultlens.api.dto.WorkspaceDtos.DeletedWorkspaceResponse;
import com.faultlens.api.dto.WorkspaceDtos.UpdateWorkspaceRequest;
import com.faultlens.api.dto.WorkspaceDtos.WorkspaceResponse;
import com.faultlens.api.workspace.WorkspaceCatalog.WorkspaceRow;
import com.faultlens.collector.service.CollectorOrchestrator;
import com.faultlens.common.exception.ConflictException;
import com.faultlens.common.exception.FaultLensException;
import com.faultlens.common.exception.ResourceNotFoundException;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Creates, changes, soft-deletes and restores workspaces (P11 / 11, 20, 23).
 *
 * <p>Two requests may pick the same slug: the database decides, and the loser is answered like
 * somebody who chose a taken slug (409 with the next free one), not with a server error.
 *
 * <p>Deleting a workspace is a soft delete by its OWNER only (never by a platform administrator who is
 * not an owner, mirroring every other {@code /api/v1/workspaces/{id}} endpoint). The default workspace
 * ({@value DefaultWorkspaceMembership#DEFAULT_WORKSPACE_ID}) and {@code PERSONAL} workspaces cannot be
 * deleted here (a personal workspace is removed with account deletion). In one transaction the
 * workspace gets {@code deleted_at} and {@code purge_after}, its sources are disabled, its pending
 * invitations are cancelled, cached alarm rules are invalidated and members' live sessions are closed;
 * API keys and access checks ignore deleted workspaces immediately. The owner recorded at deletion time
 * may restore the workspace before {@code purge_after}; sources stay disabled after restore so
 * collection never resumes silently.
 */
@Service
public class WorkspaceService {
    /** A workspace starts with one project: the last one cannot be deleted, so there is never none. */
    static final String FIRST_PROJECT_SLUG = "default";
    static final String FIRST_PROJECT_NAME = "Default";
    static final int DEFAULT_PURGE_AFTER_DAYS = 30;
    private static final String SQLSTATE_LOCK_NOT_AVAILABLE = "55P03";

    private final WorkspaceCatalog catalog;
    private final MembershipService memberships;
    private final DefaultWorkspaceMembership admins;
    private final WorkspaceAccessPolicy policy;
    private final TransactionTemplate transaction;
    private final ApplicationEventPublisher events;
    private final CollectorOrchestrator collector;
    private final int purgeAfterDays;
    private final Clock clock;

    @Autowired
    public WorkspaceService(WorkspaceCatalog catalog, MembershipService memberships,
                            DefaultWorkspaceMembership admins, WorkspaceAccessPolicy policy,
                            TransactionTemplate transaction, ApplicationEventPublisher events,
                            CollectorOrchestrator collector,
                            @Value("${faultlens.workspaces.purge-after-days:" + DEFAULT_PURGE_AFTER_DAYS + "}")
                            int purgeAfterDays) {
        this(catalog, memberships, admins, policy, transaction, events, collector, purgeAfterDays, Clock.systemUTC());
    }

    WorkspaceService(WorkspaceCatalog catalog, MembershipService memberships,
                     DefaultWorkspaceMembership admins, WorkspaceAccessPolicy policy,
                     TransactionTemplate transaction, ApplicationEventPublisher events,
                     CollectorOrchestrator collector, int purgeAfterDays, Clock clock) {
        this.catalog = catalog;
        this.memberships = memberships;
        this.admins = admins;
        this.policy = policy;
        this.transaction = transaction;
        this.events = events;
        this.collector = collector;
        this.purgeAfterDays = Math.max(0, purgeAfterDays);
        this.clock = clock;
    }

    /** Soft-deleted workspaces the caller owned that are still within their restore window. */
    public List<DeletedWorkspaceResponse> listDeleted(long userId) {
        return catalog.listRestorableDeletedOwnedBy(userId, Instant.now(clock), purgeAfterDays).stream()
                .map(row -> new DeletedWorkspaceResponse(
                        row.id(), row.slug(), row.name(), row.type(), row.deletedAt(), row.purgeAfter()))
                .toList();
    }

    /** A company workspace of the caller, who becomes its owner. */
    public WorkspaceResponse create(long userId, CreateWorkspaceRequest request) {
        String name = request.name().trim();
        long workspaceId;
        try {
            workspaceId = transaction.execute(status -> {
                // Still a platform admin now, and not being deleted at the same time.
                admins.requireActingAdmin(userId);
                String slug = SlugPolicy.claim(request.slug(), name, catalog::workspaceSlugTaken);
                long id = catalog.insertWorkspace(slug, name);
                catalog.insertMember(id, userId, WorkspaceRole.OWNER);
                catalog.insertProject(id, FIRST_PROJECT_SLUG, FIRST_PROJECT_NAME);
                return id;
            });
        } catch (DataIntegrityViolationException race) {
            SlugPolicy.claim(request.slug(), name, catalog::workspaceSlugTaken);
            throw race;
        }
        return memberships.workspaceOf(userId, workspaceId).orElseThrow();
    }

    /** Renames the workspace and/or changes its address. */
    public WorkspaceResponse update(long userId, long workspaceId, UpdateWorkspaceRequest request) {
        requireChange(request.name(), request.slug());
        policy.requireWorkspaceManager(userId, workspaceId);
        try {
            transaction.executeWithoutResult(status -> {
                WorkspaceRow current = catalog.lockWorkspace(workspaceId)
                        .orElseThrow(() -> new ResourceNotFoundException("Workspace not found", "WORKSPACE_NOT_FOUND"));
                policy.requireWorkspaceManager(userId, workspaceId);
                String name = request.name() == null ? current.name() : request.name().trim();
                String slug = request.slug() == null || request.slug().trim().equals(current.slug())
                        ? current.slug()
                        : SlugPolicy.claim(request.slug(), name, catalog::workspaceSlugTaken);
                catalog.updateWorkspace(workspaceId, slug, name);
            });
        } catch (DataIntegrityViolationException race) {
            if (request.slug() != null) {
                SlugPolicy.claim(request.slug(), "", catalog::workspaceSlugTaken);
            }
            throw race;
        }
        return memberships.workspaceOf(userId, workspaceId).orElseThrow();
    }

    /**
     * Turns a personal workspace into a company workspace, once and never back: only then can it have
     * staff accounts. Only an owner does it; the type is read and written under the workspace's row
     * lock, so two requests cannot both succeed.
     */
    public WorkspaceResponse convertToCompany(long userId, long workspaceId) {
        requireOwner(userId, workspaceId, "Only an owner can change the type of the workspace");
        transaction.executeWithoutResult(status -> {
            WorkspaceRow current = catalog.lockWorkspace(workspaceId)
                    .orElseThrow(() -> new ResourceNotFoundException("Workspace not found", "WORKSPACE_NOT_FOUND"));
            requireOwner(userId, workspaceId, "Only an owner can change the type of the workspace");
            if (current.type() == WorkspaceType.COMPANY) {
                throw new ConflictException("The workspace is a company workspace already", "ALREADY_COMPANY");
            }
            catalog.updateWorkspaceType(workspaceId, WorkspaceType.COMPANY);
        });
        return memberships.workspaceOf(userId, workspaceId).orElseThrow();
    }

    /**
     * Soft-deletes a company workspace once its OWNER has typed its name back. Effects are immediate in
     * one transaction: {@code deleted_at} and {@code purge_after} are set, all sources are disabled,
     * pending invitations are cancelled, cached alarm rules are invalidated, open live sessions are
     * closed and running collector tasks on this instance are stopped after commit.
     */
    public void delete(long userId, long workspaceId, String confirmName) {
        requireOwner(userId, workspaceId, "Only an owner can delete the workspace");
        transaction.executeWithoutResult(status -> {
            WorkspaceRow current = catalog.lockWorkspace(workspaceId)
                    .orElseThrow(WorkspaceAccessPolicy::workspaceNotFound);
            requireOwner(userId, workspaceId, "Only an owner can delete the workspace");
            if (workspaceId == DefaultWorkspaceMembership.DEFAULT_WORKSPACE_ID) {
                throw new ConflictException("The default workspace cannot be deleted", "DEFAULT_WORKSPACE_PROTECTED");
            }
            if (current.type() == WorkspaceType.PERSONAL) {
                throw new ConflictException(
                        "A personal workspace is removed when you delete your account",
                        "PERSONAL_WORKSPACE_PROTECTED");
            }
            if (confirmName == null || !current.name().equals(confirmName.trim())) {
                throw new FaultLensException("Type the name of the workspace to delete it", "CONFIRMATION_MISMATCH");
            }
            Instant now = Instant.now(clock);
            Instant purgeAfter = now.plus(Duration.ofDays(purgeAfterDays));
            List<Long> memberIds = catalog.memberUserIds(workspaceId);
            List<Long> projectIds = catalog.liveProjectIds(workspaceId);
            catalog.markWorkspaceDeleted(workspaceId, now, purgeAfter);
            catalog.disableWorkspaceSources(workspaceId);
            catalog.revokePendingInvitations(workspaceId, now);
            projectIds.forEach(projectId -> events.publishEvent(new AlarmRulesChangedEvent(projectId)));
            memberIds.forEach(memberId -> events.publishEvent(new MembershipChangedEvent(memberId)));
            afterCommit(() -> collector.stopWorkspaceSources(workspaceId));
        });
    }

    /**
     * Restores a soft-deleted workspace within its grace period. Only an OWNER recorded on the
     * workspace may restore it; everyone else (strangers, former admins/members) and requests after the
     * window receive {@code 404 WORKSPACE_NOT_FOUND} without locking the row so existence of live or
     * deleted workspaces is never revealed. Matching rows take the same {@code FOR UPDATE} lock on
     * {@code workspaces} as {@link WorkspacePurgeJob} with a short {@code lock_timeout} (answering
     * {@code 409 CONCURRENT_CHANGE} on timeout instead of hanging) so a restore racing a purge either
     * wins cleanly or loses cleanly. Sources remain disabled after restore until re-enabled.
     */
    public WorkspaceResponse restore(long userId, long workspaceId) {
        try {
            transaction.executeWithoutResult(status -> {
                Instant now = Instant.now(clock);
                catalog.lockRestorableWorkspace(workspaceId, userId, now, purgeAfterDays)
                        .orElseThrow(WorkspaceAccessPolicy::workspaceNotFound);
                catalog.markWorkspaceRestored(workspaceId);
                catalog.liveProjectIds(workspaceId)
                        .forEach(projectId -> events.publishEvent(new AlarmRulesChangedEvent(projectId)));
                catalog.memberUserIds(workspaceId)
                        .forEach(memberId -> events.publishEvent(new MembershipChangedEvent(memberId)));
            });
        } catch (DataAccessException ex) {
            if (isLockTimeout(ex)) {
                throw new ConflictException(
                        "The workspace is currently being updated; try again",
                        "CONCURRENT_CHANGE");
            }
            throw ex;
        }
        return memberships.workspaceOf(userId, workspaceId).orElseThrow(WorkspaceAccessPolicy::workspaceNotFound);
    }

    private static boolean isLockTimeout(Throwable ex) {
        if (ex instanceof PessimisticLockingFailureException) {
            return true;
        }
        Throwable cursor = ex;
        while (cursor != null) {
            if (cursor instanceof SQLException sql && SQLSTATE_LOCK_NOT_AVAILABLE.equals(sql.getSQLState())) {
                return true;
            }
            cursor = cursor.getCause();
        }
        return false;
    }

    /** The caller must be an owner: 403 for a member or an admin, 404 for everybody else. */
    private void requireOwner(long userId, long workspaceId, String deniedMessage) {
        if (policy.requireMember(userId, workspaceId) != WorkspaceRole.OWNER) {
            throw new AccessDeniedException(deniedMessage);
        }
    }

    static void requireChange(String name, String slug) {
        if (slug != null) {
            // A blank slug is a mistake, not a request to make one from the name (that is for creating).
            SlugPolicy.requireUsable(slug.trim());
        }
        if (name == null && slug == null) {
            throw new FaultLensException("Give a name or a slug to change", "EMPTY_UPDATE");
        }
    }

    private static void afterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                action.run();
            }
        });
    }
}
