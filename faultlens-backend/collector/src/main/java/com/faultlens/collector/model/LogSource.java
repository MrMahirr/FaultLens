package com.faultlens.collector.model;

import com.faultlens.common.enums.LogSourceType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import java.time.Instant;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.PartitionKey;
import org.hibernate.type.SqlTypes;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "log_sources")
public class LogSource {
    /** Set from the request's project when the source is created; it never moves to another one. */
    @Column(name = "workspace_id", nullable = false, updatable = false)
    private Long workspaceId;

    /** Part of the WHERE clause of every UPDATE and DELETE of the entity, next to the id (P11 / 7). */
    @PartitionKey
    @Column(name = "project_id", nullable = false, updatable = false)
    private Long projectId;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private LogSourceType type;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    @ToString.Exclude // may contain credentials
    private String config;

    @Builder.Default
    @Column(nullable = false)
    private boolean enabled = true;

    private Instant createdAt;
    private Instant lastSeenAt;

    /*
     * Collector health (P08, V20). Written only by SourceHealthReporter with targeted UPDATEs,
     * never by save(entity): an edit of the source must not overwrite a newer health state.
     */
    @Column(insertable = false, updatable = false)
    private String status;

    @Column(insertable = false, updatable = false)
    private String lastError;

    @Column(insertable = false, updatable = false)
    private Instant lastErrorAt;

    @Column(insertable = false, updatable = false)
    private String collectorInstance;

    /**
     * Set in memory when the persistence layer could not decrypt a secret field of {@link #config}
     * (wrong/missing key, tampered data, or a value copied from another project). Never persisted.
     */
    @Transient
    @Builder.Default
    private boolean secretUnreadable = false;

    /**
     * Initializes UTC timestamps before insert.
     */
    @PrePersist
    public void prePersist() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }
}
