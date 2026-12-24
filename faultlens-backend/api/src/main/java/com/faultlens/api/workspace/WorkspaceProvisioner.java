package com.faultlens.api.workspace;

import com.faultlens.common.exception.FaultLensException;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Provisions a newly verified account's initial workspace ({@link WorkspaceRole#OWNER}) and default
 * {@value #INITIAL_PROJECT_NAME} project inside the caller's database transaction (P11 / 13).
 */
@Service
@RequiredArgsConstructor
public class WorkspaceProvisioner {
    public static final String INITIAL_PROJECT_SLUG = "genel";
    public static final String INITIAL_PROJECT_NAME = "Genel";

    private static final int MAX_SLUG_ATTEMPTS = 20;

    private final WorkspaceCatalog catalog;

    public record ProvisionedWorkspace(long workspaceId, String slug, long projectId) {
    }

    /**
     * Creates a workspace of {@code type} owned by {@code userId} and its initial {@code Genel}
     * project atomically within the active transaction.
     */
    public ProvisionedWorkspace provisionForNewAccount(
            long userId, String username, WorkspaceType type, String workspaceName) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalTransactionStateException(
                    "Workspace provisioning requires an active transaction");
        }
        String effectiveName = workspaceName == null || workspaceName.isBlank()
                ? username
                : workspaceName.trim();
        String baseSlug = deriveBaseSlug(effectiveName, username, userId);

        String candidate = catalog.workspaceSlugTaken(baseSlug)
                ? SlugPolicy.suggest(baseSlug, catalog::workspaceSlugTaken)
                : baseSlug;

        Long workspaceId = null;
        for (int attempt = 0; attempt < MAX_SLUG_ATTEMPTS; attempt++) {
            Optional<Long> inserted = catalog.tryInsertWorkspace(candidate, effectiveName, type);
            if (inserted.isPresent()) {
                workspaceId = inserted.get();
                break;
            }
            candidate = SlugPolicy.suggest(baseSlug, catalog::workspaceSlugTaken);
        }
        if (workspaceId == null) {
            throw new FaultLensException("Could not allocate a workspace slug", "SLUG_TAKEN");
        }

        catalog.insertMember(workspaceId, userId, WorkspaceRole.OWNER);
        long projectId = catalog.insertProject(workspaceId, INITIAL_PROJECT_SLUG, INITIAL_PROJECT_NAME);
        return new ProvisionedWorkspace(workspaceId, candidate, projectId);
    }

    static String deriveBaseSlug(String workspaceName, String username, long userId) {
        String fromName = SlugPolicy.fromName(workspaceName == null ? "" : workspaceName);
        if (SlugPolicy.isUsable(fromName)) {
            return fromName;
        }
        String fromUsername = SlugPolicy.fromName(username == null ? "" : username);
        if (SlugPolicy.isUsable(fromUsername)) {
            return fromUsername;
        }
        return "ws-" + userId;
    }
}
