package com.faultlens.common.tenant;

import java.util.Objects;
import java.util.function.Supplier;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Carries a tenant scope on the current thread without propagating it to child threads.
 * Transaction synchronization remains active during after-commit callbacks, so those callbacks
 * may keep or re-enter the same scope, but cannot switch scopes until transaction cleanup finishes.
 */
public final class TenantContext {
    private static final ThreadLocal<TenantScope> CURRENT = new ThreadLocal<>();

    private TenantContext() {
    }

    /** Returns the scope bound to this thread, or {@code null} when none has been established. */
    public static TenantScope current() {
        return CURRENT.get();
    }

    /**
     * Runs with exactly the supplied scope, including no scope, then restores the caller's value.
     * Async and scheduled work need an explicit empty scope so a reused thread cannot leak context.
     */
    public static void runWithScope(TenantScope scope, Runnable work) {
        Objects.requireNonNull(work, "work");
        withScope(scope, () -> {
            work.run();
            return null;
        });
    }

    /** Runs with exactly the supplied scope, including no scope, and returns the result. */
    public static <T> T runWithScope(TenantScope scope, Supplier<T> work) {
        return withScope(scope, Objects.requireNonNull(work, "work"));
    }

    /** Runs work in a project scope and restores the previous scope on every exit path. */
    public static void runAs(long workspaceId, long projectId, Runnable work) {
        runAs(new TenantScope(workspaceId, projectId, false), work);
    }

    /** Runs work in a project scope and returns its result. */
    public static <T> T runAs(long workspaceId, long projectId, Supplier<T> work) {
        return runAs(new TenantScope(workspaceId, projectId, false), work);
    }

    /** Runs system work. The reason is required for callers to make privileged intent explicit. */
    public static void runAsSystem(String reason, Runnable work) {
        validateReason(reason);
        runAs(new TenantScope(null, null, true), work);
    }

    /** Runs system work and returns its result. */
    public static <T> T runAsSystem(String reason, Supplier<T> work) {
        validateReason(reason);
        return runAs(new TenantScope(null, null, true), work);
    }

    /** Returns the current project id, rejecting absent and system scopes. */
    public static long requireProjectId() {
        return requireProjectScope().projectId();
    }

    /** Returns the current workspace and project, rejecting absent, system and incomplete scopes. */
    public static TenantScope requireProjectScope() {
        TenantScope scope = current();
        if (scope == null || scope.system() || scope.workspaceId() == null || scope.projectId() == null) {
            throw new IllegalStateException("A project tenant scope is required");
        }
        return scope;
    }

    private static void validateReason(String reason) {
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("System scope reason must not be blank");
        }
    }

    private static void runAs(TenantScope scope, Runnable work) {
        runWithScope(scope, work);
    }

    private static <T> T runAs(TenantScope scope, Supplier<T> work) {
        return withScope(scope, Objects.requireNonNull(work, "work"));
    }

    private static <T> T withScope(TenantScope scope, Supplier<T> work) {
        TenantScope previous = CURRENT.get();
        if (TransactionSynchronizationManager.isActualTransactionActive() && !Objects.equals(previous, scope)) {
            throw new IllegalStateException("Cannot change tenant scope while a transaction is active");
        }
        CURRENT.set(scope);
        try {
            return work.get();
        } finally {
            if (previous == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(previous);
            }
        }
    }
}
