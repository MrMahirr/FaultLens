package com.faultlens.api.service;

import tools.jackson.databind.ObjectMapper;
import com.faultlens.api.ws.LogWebSocketHandler;
import com.faultlens.common.text.LocalizedText;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class InAppNotificationService {

    private final LogWebSocketHandler logWebSocketHandler;
    private final ObjectMapper objectMapper;

    /**
     * Sends an alarm to the open dashboards of its project. Everybody there gets the same message, so
     * it carries both languages ({@code title}/{@code message} Turkish, {@code *_en} English) and each
     * dashboard picks the one it shows.
     *
     * @param projectId The project of the alarm
     * @param title The alarm title
     * @param message The alarm details
     */
    public void broadcastAlarm(long projectId, LocalizedText title, LocalizedText message) {
        try {
            logWebSocketHandler.sendToProject(projectId,
                    objectMapper.writeValueAsString(bilingualPayload(title, message)));
            log.info("Sent in-app notification to project {}: {}", projectId, title.tr());
        } catch (Exception e) {
            log.error("Failed to broadcast in-app notification", e);
        }
    }

    /**
     * Shows a test notification to the user who asked for it, in all their open dashboards. Like an alarm
     * it carries both languages, so it follows the language on screen.
     */
    public void sendTest(long userId, LocalizedText title, LocalizedText message) {
        sendToUser(userId, bilingualPayload(title, message), "Failed to send the in-app test notification");
    }

    /**
     * Tells a workspace manager that the workspace has used its daily lines (P11 / 22), in all their open
     * dashboards, whichever project they are on. Best effort: the notice is also sent by e-mail.
     */
    public void notifyQuota(long userId, String title, String message) {
        sendToUser(userId, alarmPayload(title, message), "Failed to send the in-app quota notification");
    }

    private void sendToUser(long userId, Map<String, String> payload, String failure) {
        try {
            logWebSocketHandler.sendToUser(userId, objectMapper.writeValueAsString(payload));
        } catch (Exception e) {
            log.error(failure, e);
        }
    }

    private static Map<String, String> bilingualPayload(LocalizedText title, LocalizedText message) {
        Map<String, String> payload = alarmPayload(title.tr(), message.tr());
        payload.put("title_en", title.english());
        payload.put("message_en", message.english());
        return payload;
    }

    private static Map<String, String> alarmPayload(String title, String message) {
        return new HashMap<>(Map.of(
                "id", UUID.randomUUID().toString(),
                "title", title,
                "message", message,
                "timestamp", Instant.now().toString(),
                "type", "ALARM"));
    }

    /**
     * Tells one user that a log group was assigned to them (P10 / 2.2), in their dashboards of the
     * group's project. Best effort: the assignment itself is already stored and on the group's
     * timeline.
     */
    public void notifyAssigned(long projectId, long userId, long groupId, String groupMessage, String assignedBy) {
        try {
            Map<String, Object> payload = Map.of(
                "id", UUID.randomUUID().toString(),
                "type", "GROUP_ASSIGNED",
                "group_id", groupId,
                "title", "Hata grubu size atandı",
                "message", groupMessage == null ? "" : groupMessage,
                "assigned_by", assignedBy == null ? "" : assignedBy,
                "timestamp", Instant.now().toString()
            );
            logWebSocketHandler.sendToUserInProject(projectId, userId, objectMapper.writeValueAsString(payload));
        } catch (Exception e) {
            log.error("Failed to send the assignment notification", e);
        }
    }
}
