package com.faultlens.api.security;

import java.security.Principal;

/**
 * Who did something, as it is stored with the change (P11 / 7): the account's id decides later whose
 * it is, the name is only there to be shown.
 *
 * @param userId the account; null when the caller is none (an API key)
 * @param name   the name at that time; null when nobody is known
 */
public record Actor(Long userId, String name) {
    public static Actor of(Principal principal) {
        return CurrentUser.find(principal)
                .map(user -> new Actor(user.id(), user.username()))
                .orElseGet(() -> new Actor(null, principal == null ? null : principal.getName()));
    }

    /** True if the stored id is this actor's account. Without an id on either side it never is. */
    public boolean is(Long storedUserId) {
        return userId != null && userId.equals(storedUserId);
    }
}
