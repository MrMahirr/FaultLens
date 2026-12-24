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
@Table(name = "users")
public class UserAccount {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    private String username;
    private String password;
    private String email;
    private String role;
    private Instant createdAt;

    @Column(name = "platform_admin", nullable = false)
    @Builder.Default
    private boolean platformAdmin = false;

    /** When true the user may only change their password until they do so. */
    @Builder.Default
    private boolean mustChangePassword = false;

    @Column(name = "activated_at")
    private Instant activatedAt;

    @Column(name = "email_verified_at")
    private Instant emailVerifiedAt;

    /** The language the person chose ("tr"/"en"); null until they choose, then the instance language applies. */
    @Column(name = "locale")
    private String locale;

    @Column(name = "managed_by_workspace_id")
    private Long managedByWorkspaceId;

    @Column(name = "joined_by_invitation", nullable = false)
    @Builder.Default
    private boolean joinedByInvitation = false;

    @Column(name = "pending_email")
    private String pendingEmail;

    @Column(name = "pending_email_requested_at")
    private Instant pendingEmailRequestedAt;

    @Column(name = "deleted_at")
    private Instant deletedAt;

    public boolean hasPassword() {
        return password != null && !password.isBlank();
    }

    public boolean isDeleted() {
        return deletedAt != null;
    }
}
