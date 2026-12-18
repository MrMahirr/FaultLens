package com.faultlens.api.account;

import com.faultlens.api.account.AccountCreator.NewAccount;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Makes the account of a staff member of a company workspace (P11 / 18). The workspace that makes it
 * manages it ({@code users.managed_by_workspace_id}): it may reset its password, removing it closes the
 * account, the account may not delete itself or join another workspace.
 *
 * <p>The account is active at once (the company vouches for it, A5) and must replace its temporary
 * password at the first sign-in. A given e-mail address is not verified: the workspace typed it. The
 * rules for the name and the address are those of {@link AccountCreator}.
 */
@Component
@RequiredArgsConstructor
public class StaffAccounts {
    private final AccountCreator accounts;

    /** Checks and normalizes the input and hashes the temporary password, outside a transaction; see {@link AccountCreator#prepare}. */
    public NewAccount prepare(String username, String email, String temporaryPassword) {
        return accounts.prepare(username, email, temporaryPassword);
    }

    /** The first lock of the creating transaction, see {@link AccountCreator#lockNames}. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockNames(NewAccount staff) {
        accounts.lockNames(staff);
    }

    /** Inserts the account, managed by {@code workspaceId}, and returns its id; see {@link AccountCreator#create}. */
    @Transactional(propagation = Propagation.MANDATORY)
    public long create(NewAccount staff, long workspaceId) {
        return accounts.create(staff, account -> account.mustChangePassword(true).managedByWorkspaceId(workspaceId))
                .getId();
    }
}
