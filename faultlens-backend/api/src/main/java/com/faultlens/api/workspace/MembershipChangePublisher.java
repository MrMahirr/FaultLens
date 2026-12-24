package com.faultlens.api.workspace;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Tells every API instance that a user's memberships changed, so each can re-check the live
 * sessions it holds. After commit: an instance reading earlier would still see the old membership.
 *
 * <p>{@code @Async}: listeners run while the committed transaction still holds its database
 * connection and the caller waits, and a hanging Redis would keep both for its command timeout.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MembershipChangePublisher {
    /** Redis channel; the message is the user id. */
    public static final String CHANNEL = "membership-changed";

    private final StringRedisTemplate redis;

    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onMembershipChanged(MembershipChangedEvent event) {
        try {
            redis.convertAndSend(CHANNEL, Long.toString(event.userId()));
        } catch (RuntimeException ex) {
            // The change is committed; the periodic re-check (SessionAccessGuard) still closes the sessions.
            log.warn("Could not announce the membership change of user {}", event.userId(), ex);
        }
    }
}
