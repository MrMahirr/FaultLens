package com.faultlens.api.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import java.time.Instant;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "notification_settings")
public class NotificationSettings {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false, unique = true)
    private Long userId;

    @Builder.Default
    @Column(name = "email_enabled")
    private boolean emailEnabled = true;

    @Builder.Default
    @Column(name = "slack_enabled")
    private boolean slackEnabled = false;

    @Column(name = "slack_webhook", columnDefinition = "TEXT")
    @ToString.Exclude // contains secret webhook URL
    private String slackWebhook;

    /** Generic webhook (P07): JSON POST to a public https URL. */
    @Builder.Default
    @Column(name = "webhook_enabled")
    private boolean webhookEnabled = false;

    @Column(name = "webhook_url", columnDefinition = "TEXT")
    @ToString.Exclude // may contain secret token in URL
    private String webhookUrl;

    @Builder.Default
    @Column(name = "push_enabled")
    private boolean pushEnabled = false;

    @Builder.Default
    @Column(name = "mobile_enabled")
    private boolean mobileEnabled = false;

    @Column(name = "updated_at")
    private Instant updatedAt;

    /** Set in memory when the stored Slack webhook could not be decrypted. Never persisted. */
    @Transient
    @Builder.Default
    private boolean slackWebhookUnreadable = false;

    /** Set in memory when the stored generic webhook URL could not be decrypted. Never persisted. */
    @Transient
    @Builder.Default
    private boolean webhookUrlUnreadable = false;

    /** Preserved raw ciphertext while {@link #slackWebhookUnreadable} is true; never exposed by the API. */
    @Transient
    @ToString.Exclude
    private String unreadableSlackWebhookCiphertext;

    /** Preserved raw ciphertext while {@link #webhookUrlUnreadable} is true; never exposed by the API. */
    @Transient
    @ToString.Exclude
    private String unreadableWebhookUrlCiphertext;
}
