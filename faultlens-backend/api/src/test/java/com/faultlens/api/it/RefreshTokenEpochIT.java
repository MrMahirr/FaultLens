package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.faultlens.api.security.RefreshTokenStore;
import com.faultlens.api.security.RefreshTokenStore.ConsumedSession;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Revocation is an epoch bump (P11 / 14 review): a /refresh that races a password change must not
 * leave a live session behind, whatever the interleaving.
 */
class RefreshTokenEpochIT extends AbstractIntegrationTest {
    @Autowired
    private RefreshTokenStore store;

    private static long newUserId() {
        return 9_000_000_000L + ThreadLocalRandom.current().nextLong(1_000_000L);
    }

    @Test
    void revokeAllEndsEveryIssuedTokenAndLaterLoginsStillWork() {
        long userId = newUserId();
        String first = store.issue(userId).orElseThrow();
        String second = store.issue(userId).orElseThrow();

        store.revokeAllStrict(userId);

        assertThat(store.consume(first)).isEmpty();
        assertThat(store.consume(second)).isEmpty();
        String fresh = store.issue(userId).orElseThrow();
        assertThat(store.consume(fresh)).contains(userId);
    }

    @Test
    void aRefreshThatLostTheRaceToARevocationCannotResurrectTheSession() {
        long userId = newUserId();
        String token = store.issue(userId).orElseThrow();

        // /refresh: the token is consumed under the current epoch ...
        ConsumedSession consumed = store.consumeSession(token).orElseThrow();
        // ... the password changes before the rotated token is written ...
        store.revokeAllStrict(userId);
        // ... and the rotation still completes with the epoch it consumed.
        Optional<String> rotated = store.issue(userId, consumed.epoch());

        assertThat(rotated).isPresent();
        assertThat(store.consumeSession(rotated.get())).as("stale rotated token is refused").isEmpty();
    }

    @Test
    void aTokenWrittenWithAStaleEpochIsRefusedEvenIfItsKeyStillExists() {
        long userId = newUserId();
        long epochBefore = store.consumeSession(store.issue(userId).orElseThrow()).orElseThrow().epoch();
        store.revokeAllStrict(userId);

        String stale = store.issue(userId, epochBefore).orElseThrow();

        assertThat(store.consumeSession(stale)).isEmpty();
    }

    @Test
    void rotationKeepsTheSessionAliveWhenNothingWasRevoked() {
        long userId = newUserId();
        String token = store.issue(userId).orElseThrow();
        ConsumedSession consumed = store.consumeSession(token).orElseThrow();
        String rotated = store.issue(userId, consumed.epoch()).orElseThrow();

        assertThat(store.consumeSession(rotated)).isPresent();
    }
}
