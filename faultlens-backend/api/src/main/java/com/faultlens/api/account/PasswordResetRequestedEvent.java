package com.faultlens.api.account;

/**
 * Domain event published when an eligible account requests a password reset (P11 / 14).
 *
 * <p>Carries only the user id so token issuance (write transaction + invalidation of older tokens)
 * and SMTP delivery both happen asynchronously in {@link PasswordResetMailWorker}, keeping
 * {@code POST /api/v1/auth/forgot-password} read-only and constant-work across every branch.
 */
public record PasswordResetRequestedEvent(long userId) {
}
