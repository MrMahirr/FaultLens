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
        String maskedNewEmail,
        QuotaFigures quota,
        String maskedLinkedEmail) {

    public AccountMailEvent(
            Kind kind,
            String email,
            String username,
            String token,
            String locale,
            String workspaceName,
            String inviterUsername,
            String maskedNewEmail,
            QuotaFigures quota) {
        this(kind, email, username, token, locale, workspaceName, inviterUsername, maskedNewEmail, quota, null);
    }

    /** What a quota notice says: the threshold that was reached (80 or 100), and the lines used against the limit. */
    public record QuotaFigures(int threshold, long used, long limit) {
    }

    public enum Kind {
        VERIFY_EMAIL("verify_email"),
        CONFIRM_EMAIL("confirm_email"),
        EMAIL_CHANGE("email_change"),
        EMAIL_CHANGE_REQUESTED("email_change_requested"),
        ALREADY_REGISTERED("already_registered"),
        RESET_PASSWORD("reset_password"),
        SET_PASSWORD("set_password"),
        PASSWORD_CHANGED("password_changed"),
        EMAIL_CHANGED("email_changed"),
        ACCOUNT_DELETE("account_delete"),
        ACCOUNT_DELETED("account_deleted"),
        INVITATION("invitation"),
        QUOTA_NOTICE("quota_notice"),
        GOOGLE_ACCOUNT_LINKED("google_account_linked");

        private final String metricTag;

        Kind(String metricTag) {
            this.metricTag = metricTag;
        }

        public String metricTag() {
            return metricTag;
        }
    }

    public static AccountMailEvent verifyEmail(String email, String username, String token, String locale) {
        return new AccountMailEvent(Kind.VERIFY_EMAIL, email, username, token, locale, null, null, null, null);
    }

    public static AccountMailEvent confirmEmail(String email, String username, String token, String locale) {
        return new AccountMailEvent(Kind.CONFIRM_EMAIL, email, username, token, locale, null, null, null, null);
    }

    public static AccountMailEvent alreadyRegistered(String email, String username, String locale) {
        return new AccountMailEvent(Kind.ALREADY_REGISTERED, email, username, null, locale, null, null, null, null);
    }

    public static AccountMailEvent resetPassword(String email, String username, String token, String locale) {
        return new AccountMailEvent(Kind.RESET_PASSWORD, email, username, token, locale, null, null, null, null);
    }

    public static AccountMailEvent passwordChanged(String email, String username, String locale) {
        return new AccountMailEvent(Kind.PASSWORD_CHANGED, email, username, null, locale, null, null, null, null);
    }

    public static AccountMailEvent emailChanged(
            String oldEmail, String username, String maskedNewEmail, String locale) {
        return new AccountMailEvent(
                Kind.EMAIL_CHANGED, oldEmail, username, null, locale, null, null, maskedNewEmail, null);
    }

    public static AccountMailEvent emailChange(String newEmail, String username, String token, String locale) {
        return new AccountMailEvent(Kind.EMAIL_CHANGE, newEmail, username, token, locale, null, null, null, null);
    }

    public static AccountMailEvent emailChangeRequested(
            String oldEmail, String username, String maskedNewEmail, String cancelToken, String locale) {
        return new AccountMailEvent(
                Kind.EMAIL_CHANGE_REQUESTED, oldEmail, username, cancelToken, locale, null, null, maskedNewEmail, null);
    }

    public static AccountMailEvent setPassword(String email, String username, String token, String locale) {
        return new AccountMailEvent(Kind.SET_PASSWORD, email, username, token, locale, null, null, null, null);
    }

    public static AccountMailEvent accountDelete(String email, String username, String token, String locale) {
        return new AccountMailEvent(Kind.ACCOUNT_DELETE, email, username, token, locale, null, null, null, null);
    }

    public static AccountMailEvent accountDeleted(String formerEmail, String formerUsername, String locale) {
        return new AccountMailEvent(Kind.ACCOUNT_DELETED, formerEmail, formerUsername, null, locale, null, null, null, null);
    }

    public static AccountMailEvent invitation(
            String email, String workspaceName, String inviterUsername, String token, String locale) {
        return new AccountMailEvent(
                Kind.INVITATION, email, null, token, locale, workspaceName, inviterUsername, null, null);
    }

    public static AccountMailEvent quotaNotice(
            String email, String workspaceName, QuotaFigures figures, String locale) {
        return new AccountMailEvent(Kind.QUOTA_NOTICE, email, null, null, locale, workspaceName, null, null, figures);
    }

    public static AccountMailEvent googleAccountLinked(
            String email, String username, String maskedGoogleEmail, String locale) {
        return new AccountMailEvent(
                Kind.GOOGLE_ACCOUNT_LINKED, email, username, null, locale, null, null, null, null, maskedGoogleEmail);
    }

    @Override
    public String toString() {
        return "AccountMailEvent[kind=" + kind
                + ", recipient=" + AccountMailer.maskEmail(email)
                + ", locale=" + locale + "]";
    }
}
