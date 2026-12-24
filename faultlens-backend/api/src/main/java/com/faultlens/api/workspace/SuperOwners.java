package com.faultlens.api.workspace;

import com.faultlens.common.exception.ForbiddenException;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * The super owners of the installation (P11 / 22, {@code platform_owners}): their own workspaces have
 * no limits, so whoever took over such an account would get that right, and nobody but the account
 * itself may change it through the application ({@code 403 SUPER_OWNER_PROTECTED}).
 *
 * <p>The right is granted and revoked only with {@code deploy/super-owner.sh}; a closed account keeps
 * its row but is no super owner. The checks read the table without a lock: callers run them in their
 * transaction after the account's or the workspace's row lock is held, and only the script changes it.
 */
@Component
@RequiredArgsConstructor
public class SuperOwners {
    static final String CODE = "SUPER_OWNER_PROTECTED";

    private static final String PROTECTED_MESSAGE =
            "This account belongs to a super owner and only the account itself can change it";

    private final JdbcTemplate jdbc;

    /** A live account with a row in {@code platform_owners}. */
    public boolean isSuperOwner(long userId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1
                                 FROM platform_owners po
                                 JOIN users u ON u.id = po.user_id AND u.deleted_at IS NULL
                                WHERE po.user_id = ?)
                """, Boolean.class, userId));
    }

    /**
     * A live super owner is an OWNER of this workspace: such a workspace has no limits. Being only a
     * member or an admin of somebody else's workspace changes nothing.
     */
    public boolean ownsWorkspace(long workspaceId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1
                                 FROM workspace_members wm
                                 JOIN platform_owners po ON po.user_id = wm.user_id
                                 JOIN users u ON u.id = wm.user_id AND u.deleted_at IS NULL
                                WHERE wm.workspace_id = ? AND wm.role = 'OWNER')
                """, Boolean.class, workspaceId));
    }

    /** Refuses a change of another person's account when that account is a super owner's. */
    public void requireMayActOn(long actorId, long targetId) {
        if (actorId != targetId && isSuperOwner(targetId)) {
            throw new ForbiddenException(PROTECTED_MESSAGE, CODE);
        }
    }

    /** Refuses whatever this account may not go through at all (its deletion, becoming an owner). */
    public void requireNotSuperOwner(long userId, String message) {
        if (isSuperOwner(userId)) {
            throw new ForbiddenException(message, CODE);
        }
    }
}
