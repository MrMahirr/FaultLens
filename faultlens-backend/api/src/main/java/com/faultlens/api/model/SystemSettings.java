package com.faultlens.api.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "system_settings")
public class SystemSettings {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Builder.Default
    @Column(name = "log_retention_days")
    private Integer logRetentionDays = 30;

    @Builder.Default
    @Column(name = "default_engine")
    private String defaultEngine = "ai";

    @Builder.Default
    private String language = "tr";

    // Limits per workspace type (V46); the defaults match the column defaults.
    @Builder.Default
    @Column(name = "quota_personal_daily_lines")
    private Long quotaPersonalDailyLines = 100_000L;

    @Builder.Default
    @Column(name = "quota_personal_projects")
    private Integer quotaPersonalProjects = 3;

    @Builder.Default
    @Column(name = "quota_personal_members")
    private Integer quotaPersonalMembers = 5;

    @Builder.Default
    @Column(name = "quota_personal_sources")
    private Integer quotaPersonalSources = 5;

    @Builder.Default
    @Column(name = "quota_company_daily_lines")
    private Long quotaCompanyDailyLines = 1_000_000L;

    @Builder.Default
    @Column(name = "quota_company_projects")
    private Integer quotaCompanyProjects = 20;

    @Builder.Default
    @Column(name = "quota_company_members")
    private Integer quotaCompanyMembers = 50;

    @Builder.Default
    @Column(name = "quota_company_sources")
    private Integer quotaCompanySources = 50;

    @Column(name = "updated_at")
    private Instant updatedAt;
}
