package com.faultlens.api.mail;

/**
 * Domain event carrying an outbound account lifecycle e-mail to be delivered asynchronously
 * after the enclosing transaction commits (P11 / 14).
 *
 * <p>{@link #toString()} masks the recipient address and omits tokens so accidental logging can
 * never disclose PII or one-time secrets.
 */
public record AccountMailEvent(
        Kind kind,
        String email,
        String username,
        String token,
        String locale,
        String workspaceName,
        String inviterUsername,
        String maskedNewEmail) {

    public enum Kind {
        VERIFY_EMAIL("verify_email"),
        CONFIRM_EMAIL("confirm_email"),
        ALREADY_REGISTERED("already_registered"),
        RESET_PASSWORD("reset_password"),
        PASSWORD_CHANGED("password_changed"),
        EMAIL_CHANGED("email_changed"),
        INVITATION("invitation");

        private final String metricTag;

        Kind(String metricTag) {
            this.metricTag = metricTag;
        }

        public String metricTag() {
            return metricTag;
        }
    }

    public static AccountMailEvent verifyEmail(String email, String username, String token, String locale) {
        return new AccountMailEvent(Kind.VERIFY_EMAIL, email, username, token, locale, null, null, null);
    }

    public static AccountMailEvent confirmEmail(String email, String username, String token, String locale) {
        return new AccountMailEvent(Kind.CONFIRM_EMAIL, email, username, token, locale, null, null, null);
    }

    public static AccountMailEvent alreadyRegistered(String email, String username, String locale) {
        return new AccountMailEvent(Kind.ALREADY_REGISTERED, email, username, null, locale, null, null, null);
    }

    public static AccountMailEvent resetPassword(String email, String username, String token, String locale) {
        return new AccountMailEvent(Kind.RESET_PASSWORD, email, username, token, locale, null, null, null);
    }

    public static AccountMailEvent passwordChanged(String email, String username, String locale) {
        return new AccountMailEvent(Kind.PASSWORD_CHANGED, email, username, null, locale, null, null, null);
    }

    public static AccountMailEvent emailChanged(
            String oldEmail, String username, String maskedNewEmail, String locale) {
        return new AccountMailEvent(
                Kind.EMAIL_CHANGED, oldEmail, username, null, locale, null, null, maskedNewEmail);
    }

    public static AccountMailEvent invitation(
            String email, String workspaceName, String inviterUsername, String token, String locale) {
        return new AccountMailEvent(
                Kind.INVITATION, email, null, token, locale, workspaceName, inviterUsername, null);
    }

    @Override
    public String toString() {
        return "AccountMailEvent[kind=" + kind
                + ", recipient=" + AccountMailer.maskEmail(email)
                + ", locale=" + locale + "]";
    }
}
