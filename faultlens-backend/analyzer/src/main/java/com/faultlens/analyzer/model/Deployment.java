package com.faultlens.analyzer.model;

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
import org.hibernate.annotations.Generated;
import org.hibernate.generator.EventType;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "deployments")
public class Deployment {
    /** REST-created deployments use database tenant defaults until request scoping is available. */
    @Generated(event = EventType.INSERT)
    @Column(name = "workspace_id", insertable = false, updatable = false)
    private Long workspaceId;
    @Generated(event = EventType.INSERT)
    @Column(name = "project_id", insertable = false, updatable = false)
    private Long projectId;
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    private String serviceName;
    private String version;
    private String environment;
    private Instant deployedAt;
    private String deployedBy;
    private String status;
    private String notes;
}
