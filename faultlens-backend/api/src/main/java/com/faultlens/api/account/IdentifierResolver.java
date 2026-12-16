package com.faultlens.api.account;

import com.faultlens.api.model.UserAccount;
import com.faultlens.api.repository.UserAccountRepository;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Resolves a login identifier (username or e-mail) to at most one {@link UserAccount}.
 *
 * <p>Identifiers containing {@code @} are looked up by e-mail first (case-insensitive) and fall
 * back to username so legacy accounts whose username happened to contain {@code @} keep signing
 * in. Identifiers without {@code @} are looked up by username only.
 */
@Component
@RequiredArgsConstructor
public class IdentifierResolver {
    private final UserAccountRepository users;

    public Optional<UserAccount> resolve(String identifier) {
        if (identifier == null) {
            return Optional.empty();
        }
        String normalized = identifier.trim();
        if (normalized.isEmpty()) {
            return Optional.empty();
        }
        if (normalized.contains("@")) {
            // Non-ASCII text never reaches the e-mail look-up: database case folding could make it
            // "equal" to an ASCII address (see EmailPolicy).
            Optional<UserAccount> byEmail = EmailPolicy.isAscii(normalized)
                    ? users.findByEmailIgnoreCase(normalized)
                    : Optional.empty();
            return byEmail.or(() -> users.findByUsernameIgnoreCase(normalized));
        }
        return users.findByUsernameIgnoreCase(normalized);
    }
}
