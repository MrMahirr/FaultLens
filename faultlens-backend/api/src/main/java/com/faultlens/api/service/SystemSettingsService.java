package com.faultlens.api.service;

import com.faultlens.analyzer.engine.AiAnalysisEngine;
import com.faultlens.analyzer.engine.EnginePreference;
import com.faultlens.api.dto.SettingsDtos.DefaultLanguageResponse;
import com.faultlens.api.dto.SettingsDtos.QuotaLimitsRequest;
import com.faultlens.api.dto.SettingsDtos.QuotaLimitsResponse;
import com.faultlens.api.dto.SettingsDtos.QuotasRequest;
import com.faultlens.api.dto.SettingsDtos.QuotasResponse;
import com.faultlens.api.dto.SettingsDtos.SystemSettingsResponse;
import com.faultlens.api.dto.SettingsDtos.UpdateSystemSettingsRequest;
import com.faultlens.api.model.SystemSettings;
import com.faultlens.api.repository.SystemSettingsRepository;
import com.faultlens.api.workspace.DefaultWorkspaceMembership;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The singleton system settings row. Also the analyzer's {@link EnginePreference}: the default
 * engine chosen in Settings decides at analysis time whether the AI engine is used.
 */
@Service
@Transactional(readOnly = true)
public class SystemSettingsService implements EnginePreference {
    static final String ENGINE_AI = "ai";

    private final SystemSettingsRepository systemSettingsRepository;
    private final AiAnalysisEngine aiAnalysisEngine;

    private final DefaultWorkspaceMembership admins;

    public SystemSettingsService(SystemSettingsRepository systemSettingsRepository, AiAnalysisEngine aiAnalysisEngine,
                                 DefaultWorkspaceMembership admins) {
        this.systemSettingsRepository = systemSettingsRepository;
        this.aiAnalysisEngine = aiAnalysisEngine;
        this.admins = admins;
    }

    /**
     * Returns the global system settings.
     * Assumes a single record is created via Flyway migration.
     */
    public SystemSettingsResponse getSettings() {
        return toResponse(getSingletonRecord());
    }

    /** The default language alone, for users who may not see the other settings. */
    public DefaultLanguageResponse getDefaultLanguage() {
        return new DefaultLanguageResponse(getDefaultLanguageCode());
    }

    /**
     * The installation's default language ("tr" or "en"): what a user who never chose one sees and
     * what mails to such a user are written in.
     */
    public String getDefaultLanguageCode() {
        return getSingletonRecord().getLanguage();
    }

    /**
     * Updates the global system settings; the acting user must still be a platform admin in the
     * database, whatever their token says.
     */
    @Transactional
    public SystemSettingsResponse updateSettings(UpdateSystemSettingsRequest request, long actingUserId) {
        admins.requireActingAdmin(actingUserId);
        SystemSettings settings = single(systemSettingsRepository.findAllForUpdate());
        settings.setLogRetentionDays(request.logRetentionDays());
        settings.setDefaultEngine(request.defaultEngine());
        settings.setLanguage(request.language());
        applyQuotas(settings, request.quotas());
        settings.setUpdatedAt(Instant.now());
        return toResponse(systemSettingsRepository.save(settings));
    }

    /**
     * Internal helper for other services (e.g. LogRetentionJob) to get the retention days.
     */
    public int getLogRetentionDays() {
        return getSingletonRecord().getLogRetentionDays();
    }

    /**
     * True when the operator chose the AI engine. Read per analysis (analyses are throttled to
     * one per group per hour), so a change in Settings applies without a restart.
     */
    @Override
    public boolean preferAi() {
        return ENGINE_AI.equalsIgnoreCase(getSingletonRecord().getDefaultEngine());
    }

    /** Only what the request names changes; the rest of the limits stays as stored. */
    private static void applyQuotas(SystemSettings settings, QuotasRequest quotas) {
        if (quotas == null) {
            return;
        }
        QuotaLimitsRequest personal = quotas.personal();
        if (personal != null) {
            settings.setQuotaPersonalDailyLines(orKeep(personal.dailyLines(), settings.getQuotaPersonalDailyLines()));
            settings.setQuotaPersonalProjects(orKeep(personal.projects(), settings.getQuotaPersonalProjects()));
            settings.setQuotaPersonalMembers(orKeep(personal.members(), settings.getQuotaPersonalMembers()));
            settings.setQuotaPersonalSources(orKeep(personal.sources(), settings.getQuotaPersonalSources()));
        }
        QuotaLimitsRequest company = quotas.company();
        if (company != null) {
            settings.setQuotaCompanyDailyLines(orKeep(company.dailyLines(), settings.getQuotaCompanyDailyLines()));
            settings.setQuotaCompanyProjects(orKeep(company.projects(), settings.getQuotaCompanyProjects()));
            settings.setQuotaCompanyMembers(orKeep(company.members(), settings.getQuotaCompanyMembers()));
            settings.setQuotaCompanySources(orKeep(company.sources(), settings.getQuotaCompanySources()));
        }
    }

    private static <T> T orKeep(T requested, T stored) {
        return requested != null ? requested : stored;
    }

    private SystemSettingsResponse toResponse(SystemSettings settings) {
        return new SystemSettingsResponse(
                settings.getLogRetentionDays(),
                settings.getDefaultEngine(),
                settings.getLanguage(),
                aiAnalysisEngine.isAvailable(),
                new QuotasResponse(
                        new QuotaLimitsResponse(settings.getQuotaPersonalDailyLines(), settings.getQuotaPersonalProjects(),
                                settings.getQuotaPersonalMembers(), settings.getQuotaPersonalSources()),
                        new QuotaLimitsResponse(settings.getQuotaCompanyDailyLines(), settings.getQuotaCompanyProjects(),
                                settings.getQuotaCompanyMembers(), settings.getQuotaCompanySources())));
    }

    private SystemSettings getSingletonRecord() {
        return single(systemSettingsRepository.findAll());
    }

    private static SystemSettings single(List<SystemSettings> records) {
        return records.stream().findFirst()
                .orElseThrow(() -> new IllegalStateException("System settings record is missing. Migration failed?"));
    }
}
