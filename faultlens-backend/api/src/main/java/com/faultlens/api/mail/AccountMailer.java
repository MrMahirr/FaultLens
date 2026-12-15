package com.faultlens.api.mail;

/**
 * Port for outbound account lifecycle e-mails (P11 / 13).
 *
 * <p>Task 13 ships a logging implementation ({@link LoggingAccountMailer}); Task 14 replaces it
 * with an SMTP + Thymeleaf template implementation without changing registration or verification
 * callers.
 *
 * <p>TODO(task 14): the SMTP implementation MUST send asynchronously, off the request path (queue
 * or executor, after commit). Registration answers {@code 202} identically for a new, a pending and
 * an already registered address; a synchronous SMTP call would make the response time reveal which
 * of those happened. See ADR 0005 (timing).
 */
public interface AccountMailer {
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
