package com.faultlens.api.workspace;

/** A user's role in a workspace or project changed, or they were removed from it. */
public record MembershipChangedEvent(long userId) {
}
