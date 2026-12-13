package com.faultlens.api.service;

import tools.jackson.databind.ObjectMapper;
import com.faultlens.api.ws.LogWebSocketHandler;
import com.faultlens.common.tenant.TenantContext;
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
     * Sends an alarm to the open dashboards of the current project (the alarm's, carried along by
     * the notifier's task). Without a project nothing is sent.
     *
     * @param title The alarm title
     * @param message The alarm details
     */
    public void broadcastAlarm(String title, String message) {
        try {
            long projectId = TenantContext.requireProjectId();
            logWebSocketHandler.sendToProject(projectId, alarmPayload(title, message));
            log.info("Sent in-app notification to project {}: {}", projectId, title);
        } catch (Exception e) {
            log.error("Failed to broadcast in-app notification", e);
        }
    }

    /** Shows a test notification to the user who asked for it, in all their open dashboards. */
    public void sendTest(long userId, String title, String message) {
        try {
            logWebSocketHandler.sendToUser(userId, alarmPayload(title, message));
        } catch (Exception e) {
            log.error("Failed to send the in-app test notification", e);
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
