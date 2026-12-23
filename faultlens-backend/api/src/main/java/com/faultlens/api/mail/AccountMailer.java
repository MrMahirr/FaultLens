package com.faultlens.api.mail;

/**
 * Port for outbound account lifecycle e-mails (P11 / 13–14).
 *
 * <p>Implementations MUST dispatch asynchronously after transaction commit so HTTP response timing
 * never depends on SMTP availability or reveals whether an e-mail was sent.
 */
public interface AccountMailer {
    /**
     * True when outbound SMTP delivery is configured ({@code SMTP_HOST} non-blank and a mail
     * sender is available). When false, self-registration and password reset are disabled.
     */
    boolean isConfigured();

    /**
     * Sends an e-mail verification link (carrying {@code #token=<token>} in the fragment) to a
     * newly registered or unverified account.
     */
    void sendVerification(String email, String username, String token, String locale);

    /**
     * Notifies the owner of an already-registered address that a registration attempt was made
     * with their e-mail, without disclosing account existence in the HTTP response.
     */
    void sendAlreadyRegistered(String email, String username, String locale);

    /**
     * Sends a single-use password reset link (carrying {@code #token=<token>} in the fragment) to
     * an eligible activated account.
     */
    void sendPasswordReset(String email, String username, String token, String locale);

    /**
     * Notifies the account owner that their password was changed and existing sessions were revoked.
     */
    void sendPasswordChanged(String email, String username, String locale);

    /**
     * Sends an e-mail confirmation link (carrying {@code #token=<token>} in the fragment) to an
     * already-activated account whose e-mail address is not yet verified.
     */
    void sendEmailConfirmation(String email, String username, String token, String locale);

    /**
     * Notifies the previous e-mail address of an account that its e-mail address was changed.
     * {@code maskedNewEmail} is already masked (or {@code null} when the address was removed).
     */
    void sendEmailChanged(String oldEmail, String username, String maskedNewEmail, String locale);

    /**
     * Sends a confirmation link ({@code /confirm-email-change#token=...}) to the requested new
     * e-mail address. The change takes effect only after confirmation.
     */
    void sendEmailChange(String newEmail, String username, String token, String locale);

    /**
     * Notifies the current (old) e-mail address that a change to {@code maskedNewEmail} was
     * requested, with a single-use link ({@code /cancel-email-change#token=...}) that cancels it.
     */
    void sendEmailChangeRequested(
            String oldEmail, String username, String maskedNewEmail, String cancelToken, String locale);

    /**
     * Sends a single-use password setup link ({@code /reset-password#token=...}) to a passwordless
     * account's verified address.
     */
    void sendPasswordSetup(String email, String username, String token, String locale);

    /**
     * Sends a single-use account deletion confirmation link ({@code /confirm-account-deletion#token=...})
     * to a passwordless account's verified address.
     */
    void sendAccountDeleteConfirmation(String email, String username, String token, String locale);

    /**
     * Notifies the former e-mail address of a deleted account that the deletion completed.
     */
    void sendAccountDeleted(String formerEmail, String formerUsername, String locale);

    /**
     * Sends a workspace invitation link (carrying {@code #token=<token>} in the fragment).
     */
    void sendInvitation(String email, String workspaceName, String inviterUsername, String token, String locale);

    /**
     * Tells an owner or admin that their workspace has used 80 % or all (100 %) of its daily log lines
     * (P11 / 22).
     */
    void sendQuotaNotice(String email, String workspaceName, AccountMailEvent.QuotaFigures figures, String locale);

    /**
     * Notifies the account's verified e-mail address that a Google account was explicitly linked to it.
     * {@code maskedGoogleEmail} is already masked.
     */
    void sendGoogleAccountLinked(String email, String username, String maskedGoogleEmail, String locale);

    /** Masks an e-mail address for safe operational logging (never exposes full local/domain). */
    static String maskEmail(String email) {
        if (email == null || email.isBlank()) {
            return "***";
        }
        int at = email.indexOf('@');
        if (at <= 0 || at == email.length() - 1) {
            return "***";
        }
        String local = email.substring(0, at);
        String domain = email.substring(at + 1);
        String visibleLocal = local.length() <= 1 ? "*" : local.charAt(0) + "***";
        int dot = domain.lastIndexOf('.');
        String visibleDomain = dot > 1 ? domain.charAt(0) + "***" + domain.substring(dot) : "***";
        return visibleLocal + "@" + visibleDomain;
    }
}
