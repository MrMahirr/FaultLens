package com.faultlens.api.service;

import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import com.faultlens.api.ws.LogWebSocketHandler;
import com.faultlens.common.tenant.TenantContext;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class InAppNotificationServiceTest {
    private final LogWebSocketHandler handler = mock(LogWebSocketHandler.class);
    private final InAppNotificationService service = new InAppNotificationService(handler, new ObjectMapper());

    @Test
    void alarmsGoToTheProjectOfTheAlarm() {
        service.broadcastAlarm(8L, "title", "disk full");

        verify(handler).sendToProject(eq(8L), contains("disk full"));
        verifyNoMoreInteractions(handler);
    }

    @Test
    void theProjectOfTheThreadDoesNotDecideWhoSeesAnAlarm() {
        TenantContext.runAs(3L, 9L, () -> service.broadcastAlarm(8L, "title", "disk full"));

        verify(handler).sendToProject(eq(8L), contains("disk full"));
        verifyNoMoreInteractions(handler);
    }

    @Test
    void assignmentsGoToTheAssigneeInTheProjectOfTheGroup() {
        service.notifyAssigned(8L, 42L, 5L, "NullPointerException", "ayse");

        verify(handler).sendToUserInProject(eq(8L), eq(42L), contains("GROUP_ASSIGNED"));
        verifyNoMoreInteractions(handler);
    }

    @Test
    void testNotificationsGoToTheCallerOnly() {
        service.sendTest(42L, "title", "test");

        verify(handler).sendToUser(eq(42L), contains("test"));
        verifyNoMoreInteractions(handler);
    }
}
