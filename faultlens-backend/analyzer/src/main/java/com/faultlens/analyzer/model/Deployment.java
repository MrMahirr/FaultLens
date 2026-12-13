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

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "deployments")
public class Deployment {
    /** Set from the request's project when the deployment is created; it never moves to another one. */
    @Column(name = "workspace_id", nullable = false, updatable = false)
    private Long workspaceId;
    @Column(name = "project_id", nullable = false, updatable = false)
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
