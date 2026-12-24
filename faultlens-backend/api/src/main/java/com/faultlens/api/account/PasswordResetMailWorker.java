package com.faultlens.api.account;

import com.faultlens.api.account.AuthTokenService.TokenType;
import com.faultlens.api.mail.AccountMailDispatcher;
import com.faultlens.api.mail.AccountMailEvent;
import com.faultlens.api.mail.AccountMailExecutor;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Asynchronous worker for {@link PasswordResetRequestedEvent} (P11 / 14).
 *
 * <p>Runs strictly after commit (with fallback when published outside a transaction) on the
 * bounded {@link AccountMailExecutor}. Token issuance (including locking the user row and
 * invalidating older open {@code PASSWORD_RESET} tokens) executes in the worker's own database
 * transaction so the HTTP request thread performs only a read-only lookup across every branch.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PasswordResetMailWorker {
    private static final String METRIC_FAILED = "faultlens.mail.failed";
    private static final String METRIC_DROPPED = "faultlens.mail.dropped";

    private final AccountMailExecutor mailExecutor;
    private final AccountMailDispatcher mailDispatcher;
    private final AuthTokenService tokenService;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final MeterRegistry meterRegistry;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onPasswordResetRequested(PasswordResetRequestedEvent event) {
        if (event == null) {
            return;
        }
        try {
            mailExecutor.submit(() -> issueAndDeliver(event.userId()));
        } catch (TaskRejectedException ex) {
            meterRegistry.counter(METRIC_DROPPED, "kind", AccountMailEvent.Kind.RESET_PASSWORD.metricTag())
                    .increment();
            log.warn("Account mail queue full; dropped password reset request (userId={})", event.userId());
        }
    }

    void issueAndDeliver(long userId) {
        AccountMailEvent mailEvent;
        try {
            mailEvent = transaction.execute(status -> {
                List<ResetTarget> locked = jdbc.query(
                        """
                        SELECT id, username, email, password, locale, activated_at, email_verified_at,
                               managed_by_workspace_id, deleted_at
                          FROM users
                         WHERE id = ?
                           FOR UPDATE
                        """,
                        (rs, row) -> new ResetTarget(
                                rs.getLong("id"),
                                rs.getString("username"),
                                rs.getString("email"),
                                rs.getString("password") != null && !rs.getString("password").isBlank(),
                                rs.getString("locale"),
                                rs.getTimestamp("activated_at") != null,
                                rs.getTimestamp("email_verified_at") != null,
                                (Long) rs.getObject("managed_by_workspace_id"),
                                rs.getTimestamp("deleted_at") != null),
                        userId);
                if (locked.isEmpty()) {
                    return null;
                }
                ResetTarget user = locked.getFirst();
                if (!user.isEligibleForSelfReset()) {
                    return null;
                }
                String rawToken = tokenService.issue(user.id(), TokenType.PASSWORD_RESET);
                return AccountMailEvent.resetPassword(user.email(), user.username(), rawToken, user.locale());
            });
        } catch (RuntimeException ex) {
            meterRegistry.counter(METRIC_FAILED, "kind", AccountMailEvent.Kind.RESET_PASSWORD.metricTag())
                    .increment();
            log.error("Failed to issue password reset token asynchronously (userId={}, error={})",
                    userId, ex.getClass().getSimpleName());
            return;
        }

        if (mailEvent != null) {
            mailDispatcher.deliver(mailEvent);
        }
    }

    private record ResetTarget(
            long id,
            String username,
            String email,
            boolean hasPassword,
            String locale,
            boolean activated,
            boolean emailVerified,
            Long managedByWorkspaceId,
            boolean deleted) {
        boolean isEligibleForSelfReset() {
            return !deleted
                    && activated
                    && emailVerified
                    && managedByWorkspaceId == null
                    && hasPassword
                    && email != null
                    && !email.isBlank();
        }
    }
}
