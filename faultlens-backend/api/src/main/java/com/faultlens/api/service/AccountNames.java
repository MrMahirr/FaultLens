package com.faultlens.api.service;

import com.faultlens.api.model.UserAccount;
import com.faultlens.api.repository.UserAccountRepository;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * The names to show for stored accounts: the current one while the account is active (so a rename
 * is seen everywhere), {@code null} (with {@link Names#isDeleted} true) when the account was
 * anonymized/soft-deleted, or the name stored with the row when no account id is linked. One query
 * per response.
 */
@Component
@RequiredArgsConstructor
public class AccountNames {
    private final UserAccountRepository users;

    /** Looks up the names and deletion status of these accounts; nulls (unknown accounts) are fine. */
    public Names of(Collection<Long> userIds) {
        List<Long> known = userIds.stream().filter(Objects::nonNull).distinct().toList();
        return new Names(known.isEmpty() ? Map.of() : users.findAllById(known).stream()
                .collect(Collectors.toMap(
                        UserAccount::getId,
                        u -> new AccountInfo(u.getUsername(), u.isDeleted()))));
    }

    public record AccountInfo(String username, boolean deleted) {
    }

    public record Names(Map<Long, AccountInfo> byId) {
        /**
         * Without a stored name there is nobody to show, whatever the id says: a version from before
         * V31 clears only the name when it unassigns or reopens a group. When the account has been
         * soft-deleted ({@code deleted_at IS NOT NULL}), returns {@code null} so the UI renders a
         * localized "deleted user" label using {@link #isDeleted}.
         */
        public String show(Long userId, String stored) {
            if (stored == null || userId == null) {
                return stored;
            }
            AccountInfo info = byId.get(userId);
            if (info == null) {
                return stored;
            }
            return info.deleted() ? null : info.username();
        }

        /** True when {@code userId} resolves to a soft-deleted/anonymized user account. */
        public boolean isDeleted(Long userId, String stored) {
            if (stored == null || userId == null) {
                return false;
            }
            AccountInfo info = byId.get(userId);
            return info != null && info.deleted();
        }
    }
}
