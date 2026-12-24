package com.faultlens.api.controller;

import com.faultlens.api.dto.SettingsDtos.SystemSettingsResponse;
import com.faultlens.api.dto.SettingsDtos.UpdateSystemSettingsRequest;
import com.faultlens.api.security.CurrentUser;
import com.faultlens.api.security.Roles;
import com.faultlens.api.service.SystemSettingsService;
import com.faultlens.common.dto.ApiResponse;
import jakarta.validation.Valid;
import java.security.Principal;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Settings of the whole installation (retention, analysis engine, default language), for platform
 * admins only (P11 / 11). They belong to no workspace.
 */
@RestController
@RequestMapping("/api/v1/platform/settings")
@RequiredArgsConstructor
@PreAuthorize(Roles.PLATFORM_ADMIN_ONLY)
public class PlatformSettingsController {
    private final SystemSettingsService systemSettingsService;

    @GetMapping
    public ResponseEntity<ApiResponse<SystemSettingsResponse>> get() {
        return ResponseEntity.ok(ApiResponse.ok(systemSettingsService.getSettings()));
    }

    @PutMapping
    public ResponseEntity<ApiResponse<SystemSettingsResponse>> update(
            @Valid @RequestBody UpdateSystemSettingsRequest request, Principal principal) {
        return ResponseEntity.ok(ApiResponse.ok(
                systemSettingsService.updateSettings(request, CurrentUser.require(principal).id())));
    }
}
