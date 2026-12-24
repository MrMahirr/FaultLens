package com.faultlens.api.redis;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.faultlens.api.ws.LogWebSocketHandler;
import com.faultlens.api.ws.SessionAccessGuard;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.DefaultMessage;

/** What the Redis subscribers do with a message, whoever sent it. */
class RealtimeLogListenerTest {
    private final LogWebSocketHandler handler = mock(LogWebSocketHandler.class);
    private final SessionAccessGuard accessGuard = mock(SessionAccessGuard.class);

    @Test
    void forwardsAMessageToTheProjectOfItsChannel() {
        new RealtimeLogListener(handler).onMessage(message("log-realtime:8", "{\"message\":\"ğ\"}"), null);

        verify(handler).sendToProject(8L, "{\"message\":\"ğ\"}");
    }

    @Test
    void ignoresMalformedChannels() {
        RealtimeLogListener listener = new RealtimeLogListener(handler);
        for (String channel : new String[] {"log-realtime:", "log-realtime:abc", "log-realtime:-1", "log-realtime:8:9"}) {
            listener.onMessage(message(channel, "{}"), null);
        }

        verifyNoInteractions(handler);
    }

    @Test
    void membershipChangesAreCheckedForTheNamedUser() {
        new MembershipChangeListener(accessGuard).onMessage(message("membership-changed", "42"), null);

        verify(accessGuard).recheckUser(42L);
    }

    @Test
    void ignoresMembershipChangesWithoutAUserId() {
        new MembershipChangeListener(accessGuard).onMessage(message("membership-changed", "all"), null);

        verifyNoInteractions(accessGuard);
    }

    private static DefaultMessage message(String channel, String body) {
        return new DefaultMessage(channel.getBytes(StandardCharsets.UTF_8), body.getBytes(StandardCharsets.UTF_8));
    }
}
