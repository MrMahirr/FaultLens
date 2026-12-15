package com.faultlens.api.controller;

import com.faultlens.api.dto.SettingsDtos.NotificationSettingsResponse;
import com.faultlens.api.dto.SettingsDtos.DefaultLanguageResponse;
import com.faultlens.api.dto.SettingsDtos.UpdateNotificationRequest;
import com.faultlens.api.service.NotificationSettingsService;
import com.faultlens.api.service.SystemSettingsService;
import com.faultlens.api.security.CurrentUser;
import com.faultlens.common.dto.ApiResponse;
import jakarta.validation.Valid;
import java.security.Principal;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/settings")
@RequiredArgsConstructor
public class SettingsController {

    private final NotificationSettingsService notificationSettingsService;
    private final SystemSettingsService systemSettingsService;

    /**
     * Returns notification preferences for the authenticated user.
     */
    @GetMapping("/notifications")
    public ResponseEntity<ApiResponse<NotificationSettingsResponse>> getNotifications(Principal principal) {
        return ResponseEntity.ok(ApiResponse.ok(notificationSettingsService.getByUserId(CurrentUser.require(principal).id())));
    }

    /**
     * Updates notification preferences for the authenticated user.
     */
    @PutMapping("/notifications")
    public ResponseEntity<ApiResponse<NotificationSettingsResponse>> updateNotifications(
            Principal principal,
            @Valid @RequestBody UpdateNotificationRequest request) {
        return ResponseEntity.ok(ApiResponse.ok(notificationSettingsService.update(CurrentUser.require(principal).id(), request)));
    }

    /**
     * Returns the installation's default language. Every signed-in user reads it (the interface
     * starts in it); the other system settings are for platform admins ({@code /platform/settings}).
     */
    @GetMapping("/language")
    public ResponseEntity<ApiResponse<DefaultLanguageResponse>> getDefaultLanguage() {
        return ResponseEntity.ok(ApiResponse.ok(systemSettingsService.getDefaultLanguage()));
    }
}
