package com.faultlens.api.oauth;

/**
 * Outcome of resolving or linking a Google OIDC identity against local FaultLens accounts.
 *
 * <p>{@code sessionEpoch} is captured under the account's row lock for sign-in / creation outcomes
 * so the refresh token issued by the callback is bound to the epoch observed while the identity was
 * verified (a concurrent recovery that bumps the epoch invalidates it).
 */
public record LinkResult(Outcome outcome, Long userId, Long sessionEpoch) {
    public LinkResult(Outcome outcome, Long userId) {
        this(outcome, userId, null);
    }

    public enum Outcome {
        SIGNED_IN,
        CREATED,
        LINKED,
        LINK_REQUIRED,
        LINK_EXPIRED,
        UNAVAILABLE,
        ACCOUNT_MANAGED,
        EMAIL_UNVERIFIED,
        REGISTRATION_DISABLED,
        ACCOUNT_DISABLED,
        IDENTITY_IN_USE,
        IDENTITY_ALREADY_LINKED
    }

    public static LinkResult signedIn(long userId, long sessionEpoch) {
        return new LinkResult(Outcome.SIGNED_IN, userId, sessionEpoch);
    }

    public static LinkResult created(long userId, long sessionEpoch) {
        return new LinkResult(Outcome.CREATED, userId, sessionEpoch);
    }

    public static LinkResult linked(long userId) {
        return new LinkResult(Outcome.LINKED, userId, null);
    }

    public static LinkResult linkRequired() {
        return new LinkResult(Outcome.LINK_REQUIRED, null, null);
    }

    public static LinkResult linkExpired() {
        return new LinkResult(Outcome.LINK_EXPIRED, null, null);
    }

    public static LinkResult unavailable() {
        return new LinkResult(Outcome.UNAVAILABLE, null, null);
    }

    public static LinkResult accountManaged() {
        return new LinkResult(Outcome.ACCOUNT_MANAGED, null, null);
    }

    public static LinkResult emailUnverified() {
        return new LinkResult(Outcome.EMAIL_UNVERIFIED, null, null);
    }

    public static LinkResult registrationDisabled() {
        return new LinkResult(Outcome.REGISTRATION_DISABLED, null, null);
    }

    public static LinkResult accountDisabled() {
        return new LinkResult(Outcome.ACCOUNT_DISABLED, null, null);
    }

    public static LinkResult identityInUse() {
        return new LinkResult(Outcome.IDENTITY_IN_USE, null, null);
    }

    public static LinkResult identityAlreadyLinked() {
        return new LinkResult(Outcome.IDENTITY_ALREADY_LINKED, null, null);
    }
}
