package com.faultlens.api.service;

import tools.jackson.databind.ObjectMapper;
import com.faultlens.api.ws.LogWebSocketHandler;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class InAppNotificationService {

    private final LogWebSocketHandler logWebSocketHandler;
    private final ObjectMapper objectMapper;

    /**
     * Sends an alarm to the open dashboards of its project.
     *
     * @param projectId The project of the alarm
     * @param title The alarm title
     * @param message The alarm details
     */
    public void broadcastAlarm(long projectId, String title, String message) {
        try {
            logWebSocketHandler.sendToProject(projectId, alarmPayload(title, message));
            log.info("Sent in-app notification to project {}: {}", projectId, title);
        } catch (Exception e) {
            log.error("Failed to broadcast in-app notification", e);
        }
    }

    /** Shows a test notification to the user who asked for it, in all their open dashboards. */
    public void sendTest(long userId, String title, String message) {
        sendToUser(userId, title, message, "Failed to send the in-app test notification");
    }

    /**
     * Tells a workspace manager that the workspace has used its daily lines (P11 / 22), in all their open
     * dashboards, whichever project they are on. Best effort: the notice is also sent by e-mail.
     */
    public void notifyQuota(long userId, String title, String message) {
        sendToUser(userId, title, message, "Failed to send the in-app quota notification");
    }

    private void sendToUser(long userId, String title, String message, String failure) {
        try {
            logWebSocketHandler.sendToUser(userId, alarmPayload(title, message));
        } catch (Exception e) {
            log.error(failure, e);
        }
    }

    private String alarmPayload(String title, String message) {
        return objectMapper.writeValueAsString(Map.of(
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
