package com.faultlens.api.oauth;

/**
 * Outcome of resolving or linking a Google OIDC identity against local FaultLens accounts.
 */
public record LinkResult(Outcome outcome, Long userId) {
    public enum Outcome {
        SIGNED_IN,
        CREATED,
        LINKED,
        LINK_REQUIRED,
        ACCOUNT_MANAGED,
        EMAIL_UNVERIFIED,
        REGISTRATION_DISABLED,
        ACCOUNT_DISABLED,
        IDENTITY_IN_USE,
        IDENTITY_ALREADY_LINKED
    }

    public static LinkResult signedIn(long userId) {
        return new LinkResult(Outcome.SIGNED_IN, userId);
    }

    public static LinkResult created(long userId) {
        return new LinkResult(Outcome.CREATED, userId);
    }

    public static LinkResult linked(long userId) {
        return new LinkResult(Outcome.LINKED, userId);
    }

    public static LinkResult linkRequired() {
        return new LinkResult(Outcome.LINK_REQUIRED, null);
    }

    public static LinkResult accountManaged() {
        return new LinkResult(Outcome.ACCOUNT_MANAGED, null);
    }

    public static LinkResult emailUnverified() {
        return new LinkResult(Outcome.EMAIL_UNVERIFIED, null);
    }

    public static LinkResult registrationDisabled() {
        return new LinkResult(Outcome.REGISTRATION_DISABLED, null);
    }

    public static LinkResult accountDisabled() {
        return new LinkResult(Outcome.ACCOUNT_DISABLED, null);
    }

    public static LinkResult identityInUse() {
        return new LinkResult(Outcome.IDENTITY_IN_USE, null);
    }

    public static LinkResult identityAlreadyLinked() {
        return new LinkResult(Outcome.IDENTITY_ALREADY_LINKED, null);
    }
}
