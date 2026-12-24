package com.faultlens.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.faultlens.analyzer.engine.AiAnalysisEngine;
import com.faultlens.api.dto.SettingsDtos.QuotaLimitsRequest;
import com.faultlens.api.dto.SettingsDtos.QuotasRequest;
import com.faultlens.api.dto.SettingsDtos.SystemSettingsResponse;
import com.faultlens.api.dto.SettingsDtos.UpdateSystemSettingsRequest;
import com.faultlens.api.model.SystemSettings;
import com.faultlens.api.repository.SystemSettingsRepository;
import com.faultlens.api.workspace.DefaultWorkspaceMembership;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SystemSettingsServiceTest {
    private SystemSettingsService service;

    @BeforeEach
    void setUp() {
        SystemSettingsRepository repository = mock(SystemSettingsRepository.class);
        SystemSettings stored = SystemSettings.builder().id(1L).build();
        when(repository.findAllForUpdate()).thenReturn(List.of(stored));
        when(repository.save(any(SystemSettings.class))).thenAnswer(invocation -> invocation.getArgument(0));
        service = new SystemSettingsService(repository, mock(AiAnalysisEngine.class), mock(DefaultWorkspaceMembership.class));
    }

    @Test
    void limitsChange() {
        QuotasRequest quotas = new QuotasRequest(new QuotaLimitsRequest(10L, 1, 2, 3), new QuotaLimitsRequest(20L, 4, 5, 6));

        SystemSettingsResponse response = service.updateSettings(request(quotas), 1L);

        assertThat(response.quotas().personal()).satisfies(q -> {
            assertThat(q.dailyLines()).isEqualTo(10);
            assertThat(q.projects()).isEqualTo(1);
            assertThat(q.members()).isEqualTo(2);
            assertThat(q.sources()).isEqualTo(3);
        });
        assertThat(response.quotas().company().dailyLines()).isEqualTo(20);
        assertThat(response.quotas().company().sources()).isEqualTo(6);
    }

    @Test
    void missingValuesKeepTheStoredOnes() {
        service.updateSettings(request(new QuotasRequest(new QuotaLimitsRequest(10L, 1, 2, 3), null)), 1L);

        SystemSettingsResponse partial = service.updateSettings(
                request(new QuotasRequest(new QuotaLimitsRequest(null, 7, null, null), null)), 1L);
        assertThat(partial.quotas().personal().dailyLines()).isEqualTo(10);
        assertThat(partial.quotas().personal().projects()).isEqualTo(7);
        assertThat(partial.quotas().personal().members()).isEqualTo(2);
        assertThat(partial.quotas().company().projects()).isEqualTo(20); // the default, never named

        SystemSettingsResponse without = service.updateSettings(request(null), 1L);
        assertThat(without.quotas()).isEqualTo(partial.quotas());
    }

    private static UpdateSystemSettingsRequest request(QuotasRequest quotas) {
        return new UpdateSystemSettingsRequest(30, "rule", "tr", quotas);
    }
}
