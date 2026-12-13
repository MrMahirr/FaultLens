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
 * The names to show for stored accounts: the current one while the account exists, so a rename is
 * seen everywhere, otherwise the name stored with the row. One query per response.
 */
@Component
@RequiredArgsConstructor
public class AccountNames {
    private final UserAccountRepository users;

    /** Looks up the names of these accounts; nulls (unknown accounts) are fine. */
    public Names of(Collection<Long> userIds) {
        List<Long> known = userIds.stream().filter(Objects::nonNull).distinct().toList();
        return new Names(known.isEmpty() ? Map.of() : users.findAllById(known).stream()
                .collect(Collectors.toMap(UserAccount::getId, UserAccount::getUsername)));
    }

    public record Names(Map<Long, String> byId) {
        /**
         * Without a stored name there is nobody to show, whatever the id says: a version from before
         * V31 clears only the name when it unassigns or reopens a group.
         */
        public String show(Long userId, String stored) {
            return stored == null || userId == null ? stored : byId.getOrDefault(userId, stored);
        }
    }
}
