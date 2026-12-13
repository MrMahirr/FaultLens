package com.faultlens.api.security;

import java.security.Principal;
import java.util.Optional;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.Authentication;

/** Stable authenticated identity keeps account ownership intact across username changes. */
public record CurrentUser(long id, String username) implements Principal {
    /**
     * Resolves this account identity from Spring MVC's principal argument, which may be its
     * authentication wrapper rather than the wrapped principal itself.
     */
    public static CurrentUser require(Principal principal) {
        return find(principal)
                .orElseThrow(() -> new BadCredentialsException("Authenticated user identity is required"));
    }

    /** As {@link #require}, but empty when the caller is no account (an API key). */
    public static Optional<CurrentUser> find(Principal principal) {
        if (principal instanceof CurrentUser currentUser) {
            return Optional.of(currentUser);
        }
        if (principal instanceof Authentication authentication
                && authentication.getPrincipal() instanceof CurrentUser currentUser) {
            return Optional.of(currentUser);
        }
        return Optional.empty();
    }

    @Override
    public String getName() {
        return username;
    }
}
