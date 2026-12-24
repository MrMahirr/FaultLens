package com.faultlens.api.model;

import jakarta.persistence.Enumerated;
import jakarta.persistence.EnumType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import com.faultlens.common.enums.Severity;
import java.time.Instant;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.PartitionKey;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "alarms")
public class Alarm {

    /** Set when the alarm is raised; it never moves to another project. */
    @Column(name = "workspace_id", nullable = false, updatable = false)
    private Long workspaceId;

    /** Part of the WHERE clause of every UPDATE and DELETE of the entity, next to the id (P11 / 7). */
    @PartitionKey
    @Column(name = "project_id", nullable = false, updatable = false)
    private Long projectId;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "rule_id")
    private String ruleId;

    @Column(name = "rule_name", nullable = false)
    private String ruleName;

    @Column(name = "source_id")
    private Long sourceId;

    @Enumerated(EnumType.STRING)
    @Column(name = "severity", nullable = false)
    private Severity severity;

    /** The rule that raised this alarm; null for built-in sources (rule_id e.g. AI_ANALYSIS). */
    @Column(name = "alarm_rule_id")
    private Long alarmRuleId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private AlarmStatus status;

    @Column(name = "message", columnDefinition = "TEXT")
    private String message;

    /** English of {@link #message}; null for alarms raised by earlier versions. */
    @Column(name = "message_en", columnDefinition = "TEXT")
    private String messageEn;

    @Column(name = "triggered_at", nullable = false)
    private Instant triggeredAt;

    @Column(name = "resolved_at")
    private Instant resolvedAt;
}
