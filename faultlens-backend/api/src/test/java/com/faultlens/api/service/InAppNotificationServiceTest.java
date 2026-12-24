package com.faultlens.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import com.faultlens.common.text.LocalizedText;
import com.faultlens.api.ws.LogWebSocketHandler;
import com.faultlens.common.tenant.TenantContext;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.ObjectMapper;

class InAppNotificationServiceTest {
    private static final LocalizedText TITLE = new LocalizedText("başlık", "title");
    private static final LocalizedText DISK_FULL = new LocalizedText("disk doldu", "disk full");

    private final LogWebSocketHandler handler = mock(LogWebSocketHandler.class);
    private final InAppNotificationService service = new InAppNotificationService(handler, new ObjectMapper());

    @Test
    void alarmsGoToTheProjectOfTheAlarm() {
        service.broadcastAlarm(8L, TITLE, DISK_FULL);

        verify(handler).sendToProject(eq(8L), contains("disk full"));
        verifyNoMoreInteractions(handler);
    }

    @Test
    void theProjectOfTheThreadDoesNotDecideWhoSeesAnAlarm() {
        TenantContext.runAs(3L, 9L, () -> service.broadcastAlarm(8L, TITLE, DISK_FULL));

        verify(handler).sendToProject(eq(8L), contains("disk full"));
        verifyNoMoreInteractions(handler);
    }

    @Test
    void anAlarmCarriesBothLanguagesForEveryDashboardToChooseFrom() {
        service.broadcastAlarm(8L, TITLE, DISK_FULL);

        ArgumentCaptor<String> sent = ArgumentCaptor.forClass(String.class);
        verify(handler).sendToProject(eq(8L), sent.capture());
        assertThat(new ObjectMapper().readTree(sent.getValue()).propertyStream()
                .filter(field -> field.getKey().startsWith("title") || field.getKey().startsWith("message"))
                .collect(Collectors.toMap(Map.Entry::getKey, field -> field.getValue().asText())))
                .isEqualTo(Map.of("title", "başlık", "title_en", "title",
                        "message", "disk doldu", "message_en", "disk full"));
    }

    @Test
    void assignmentsGoToTheAssigneeInTheProjectOfTheGroup() {
        service.notifyAssigned(8L, 42L, 5L, "NullPointerException", "ayse");

        verify(handler).sendToUserInProject(eq(8L), eq(42L), contains("GROUP_ASSIGNED"));
        verifyNoMoreInteractions(handler);
    }

    @Test
    void testNotificationsGoToTheCallerOnly() {
        service.sendTest(42L, TITLE, DISK_FULL);

        verify(handler).sendToUser(eq(42L), contains("\"message_en\":\"disk full\""));
        verifyNoMoreInteractions(handler);
    }
}
