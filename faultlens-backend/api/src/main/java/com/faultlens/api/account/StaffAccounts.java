package com.faultlens.api.account;

import com.faultlens.api.account.AccountCreator.NewAccount;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Makes the account of a staff member of a company workspace (P11 / 18, 23). The workspace that
 * makes it manages it ({@code users.managed_by_workspace_id}): it may reset its password, removing
 * it closes the account, and the account may not delete itself or join another workspace.
 *
 * <p>The account is active at once (the company vouches for it, A5) and must replace its temporary
 * password at the first sign-in. Any e-mail address typed by the manager is stored ONLY in
 * {@code users.pending_email} (with {@code pending_email_requested_at}) while {@code users.email}
 * stays {@code NULL} until the staff member confirms it through the {@code EMAIL_CHANGE} link:
 * managers therefore never block other people's addresses or probe whether an address is registered.
 */
@Component
@RequiredArgsConstructor
public class StaffAccounts {
    private final AccountCreator accounts;

    /** Checks and normalizes the input and hashes the temporary password, outside a transaction; see {@link AccountCreator#prepare}. */
    public NewAccount prepare(String username, String email, String temporaryPassword) {
        return accounts.prepare(username, email, temporaryPassword);
    }

    /**
     * Takes the advisory lock on the username only: the optional typed e-mail goes to
     * {@code users.pending_email} rather than claiming {@code users.email}.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockNames(NewAccount staff) {
        accounts.lockNames(withoutEmail(staff));
    }

    /**
     * Inserts the account, managed by {@code workspaceId}, with {@code users.email = NULL} and any
     * typed address placed in {@code users.pending_email}, and returns its id.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public long create(NewAccount staff, long workspaceId) {
        String pendingEmail = staff.email();
        Instant now = Instant.now();
        return accounts.create(withoutEmail(staff), account -> {
            account.mustChangePassword(true).managedByWorkspaceId(workspaceId);
            if (pendingEmail != null) {
                account.pendingEmail(pendingEmail).pendingEmailRequestedAt(now);
            }
        }).getId();
    }

    private static NewAccount withoutEmail(NewAccount staff) {
        return new NewAccount(staff.username(), null, staff.passwordHash());
    }
}
