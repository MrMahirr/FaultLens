package com.faultlens.api.notification;

import com.faultlens.api.model.AlarmChannel;
import com.faultlens.api.service.InAppNotificationService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** WebSocket message to every open dashboard of the alarm's project. */
@Component
@RequiredArgsConstructor
public class InAppChannel implements ProjectChannel {
    private final InAppNotificationService inApp;

    @Override
    public AlarmChannel type() {
        return AlarmChannel.IN_APP;
    }

    @Override
    public boolean send(long projectId, Notification notification) {
        inApp.broadcastAlarm(projectId, notification.title(), notification.message());
        return true;
    }
}
