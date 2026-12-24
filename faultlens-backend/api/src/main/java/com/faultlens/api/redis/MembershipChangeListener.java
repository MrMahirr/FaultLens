package com.faultlens.api.redis;

import com.faultlens.api.ws.SessionAccessGuard;
import com.faultlens.common.tenant.TenantIds;
import java.nio.charset.StandardCharsets;
import java.util.OptionalLong;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.stereotype.Component;

/** Re-checks this instance's live sessions of a user whose memberships changed on any instance. */
@Slf4j
@Component
@RequiredArgsConstructor
public class MembershipChangeListener implements MessageListener {
    private final SessionAccessGuard accessGuard;

    @Override
    public void onMessage(Message message, byte[] pattern) {
        String body = new String(message.getBody(), StandardCharsets.UTF_8);
        OptionalLong userId = TenantIds.parse(body);
        if (userId.isEmpty()) {
            log.warn("Ignoring a membership change without a valid user id");
            return;
        }
        accessGuard.recheckUser(userId.getAsLong());
    }
}
