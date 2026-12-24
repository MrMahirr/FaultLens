package com.faultlens.api.redis;

import com.faultlens.api.ws.LogWebSocketHandler;
import com.faultlens.processor.realtime.RealtimeLogChannel;
import java.nio.charset.StandardCharsets;
import java.util.OptionalLong;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.stereotype.Component;

/** Forwards live log entries from Redis to the WebSocket sessions of the project they belong to. */
@Slf4j
@Component
@RequiredArgsConstructor
public class RealtimeLogListener implements MessageListener {
    private final LogWebSocketHandler webSocketHandler;

    @Override
    public void onMessage(Message message, byte[] pattern) {
        String channel = new String(message.getChannel(), StandardCharsets.UTF_8);
        OptionalLong projectId = RealtimeLogChannel.projectId(channel);
        if (projectId.isEmpty()) {
            log.warn("Ignoring a live log message on the malformed channel '{}'", channel);
            return;
        }
        webSocketHandler.sendToProject(projectId.getAsLong(), new String(message.getBody(), StandardCharsets.UTF_8));
    }
}
