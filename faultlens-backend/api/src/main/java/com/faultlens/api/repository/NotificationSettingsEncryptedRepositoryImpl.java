package com.faultlens.api.repository;

import com.faultlens.api.model.NotificationSettings;
import com.faultlens.api.notification.NotificationSettingsSecrets;
import com.faultlens.api.notification.NotificationSettingsSecrets.DecryptOutcome;
import com.faultlens.common.crypto.SecretCipher;
import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.annotation.Transactional;

/**
 * Spring Data fragment implementation for {@link NotificationSettingsEncryptedRepository}.
 *
 * <p>Detaches entities before placing plain-text webhook URLs on them so Hibernate dirty checking
 * can never flush plain text back to {@code notification_settings} on a read transaction.
 */
@Slf4j
class NotificationSettingsEncryptedRepositoryImpl implements NotificationSettingsEncryptedRepository {
    private final EntityManager entityManager;
    private final SecretCipher secretCipher;

    NotificationSettingsEncryptedRepositoryImpl(EntityManager entityManager, SecretCipher secretCipher) {
        this.entityManager = entityManager;
        this.secretCipher = secretCipher;
    }

    @Override
    @Transactional
    @SuppressWarnings("unchecked")
    public <S extends NotificationSettings> S save(S settings) {
        String plainSlack = settings.getSlackWebhook();
        String plainWebhook = settings.getWebhookUrl();

        boolean keepUnreadableSlack = settings.isSlackWebhookUnreadable()
                && (plainSlack == null || plainSlack.isBlank());
        boolean keepUnreadableWebhook = settings.isWebhookUrlUnreadable()
                && (plainWebhook == null || plainWebhook.isBlank());

        String preservedSlack = null;
        if (keepUnreadableSlack) {
            preservedSlack = settings.getUnreadableSlackWebhookCiphertext();
            if (preservedSlack == null && settings.getId() != null) {
                preservedSlack = loadRawColumn(settings.getId(), "slackWebhook");
            }
        }
        String preservedWebhook = null;
        if (keepUnreadableWebhook) {
            preservedWebhook = settings.getUnreadableWebhookUrlCiphertext();
            if (preservedWebhook == null && settings.getId() != null) {
                preservedWebhook = loadRawColumn(settings.getId(), "webhookUrl");
            }
        }

        String storedSlack = keepUnreadableSlack
                ? preservedSlack
                : NotificationSettingsSecrets.encrypt(
                        plainSlack, settings.getUserId(), NotificationSettingsSecrets.COLUMN_SLACK_WEBHOOK, secretCipher);
        String storedWebhook = keepUnreadableWebhook
                ? preservedWebhook
                : NotificationSettingsSecrets.encrypt(
                        plainWebhook, settings.getUserId(), NotificationSettingsSecrets.COLUMN_WEBHOOK_URL, secretCipher);

        NotificationSettings toPersist = NotificationSettings.builder()
                .id(settings.getId())
                .userId(settings.getUserId())
                .emailEnabled(settings.isEmailEnabled())
                .slackEnabled(settings.isSlackEnabled())
                .slackWebhook(storedSlack)
                .webhookEnabled(settings.isWebhookEnabled())
                .webhookUrl(storedWebhook)
                .pushEnabled(settings.isPushEnabled())
                .mobileEnabled(settings.isMobileEnabled())
                .updatedAt(settings.getUpdatedAt())
                .build();

        NotificationSettings persisted;
        if (toPersist.getId() == null) {
            entityManager.persist(toPersist);
            persisted = toPersist;
        } else {
            persisted = entityManager.merge(toPersist);
        }
        entityManager.flush();
        entityManager.detach(persisted);
        persisted.setSlackWebhook(keepUnreadableSlack ? null : plainSlack);
        persisted.setWebhookUrl(keepUnreadableWebhook ? null : plainWebhook);
        persisted.setSlackWebhookUnreadable(keepUnreadableSlack);
        persisted.setWebhookUrlUnreadable(keepUnreadableWebhook);
        persisted.setUnreadableSlackWebhookCiphertext(keepUnreadableSlack ? preservedSlack : null);
        persisted.setUnreadableWebhookUrlCiphertext(keepUnreadableWebhook ? preservedWebhook : null);
        return (S) persisted;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<NotificationSettings> findByUserId(Long userId) {
        List<NotificationSettings> found = entityManager.createQuery(
                        "select s from NotificationSettings s where s.userId = :userId", NotificationSettings.class)
                .setParameter("userId", userId)
                .getResultList();
        if (found.isEmpty()) {
            return Optional.empty();
        }
        NotificationSettings settings = found.getFirst();
        entityManager.detach(settings);

        String rawSlack = settings.getSlackWebhook();
        DecryptOutcome slack = NotificationSettingsSecrets.decrypt(
                rawSlack, settings.getUserId(),
                NotificationSettingsSecrets.COLUMN_SLACK_WEBHOOK, secretCipher);
        if (slack.unreadable()) {
            log.warn("Could not decrypt stored {} for user {}: {}",
                    NotificationSettingsSecrets.COLUMN_SLACK_WEBHOOK, settings.getUserId(), slack.errorMessage());
        }
        settings.setSlackWebhook(slack.value());
        settings.setSlackWebhookUnreadable(slack.unreadable());
        settings.setUnreadableSlackWebhookCiphertext(slack.unreadable() ? rawSlack : null);

        String rawWebhook = settings.getWebhookUrl();
        DecryptOutcome webhook = NotificationSettingsSecrets.decrypt(
                rawWebhook, settings.getUserId(),
                NotificationSettingsSecrets.COLUMN_WEBHOOK_URL, secretCipher);
        if (webhook.unreadable()) {
            log.warn("Could not decrypt stored {} for user {}: {}",
                    NotificationSettingsSecrets.COLUMN_WEBHOOK_URL, settings.getUserId(), webhook.errorMessage());
        }
        settings.setWebhookUrl(webhook.value());
        settings.setWebhookUrlUnreadable(webhook.unreadable());
        settings.setUnreadableWebhookUrlCiphertext(webhook.unreadable() ? rawWebhook : null);

        return Optional.of(settings);
    }

    private String loadRawColumn(Long id, String fieldName) {
        List<String> rows = entityManager.createQuery(
                        "select s." + fieldName + " from NotificationSettings s where s.id = :id", String.class)
                .setParameter("id", id)
                .getResultList();
        return rows.isEmpty() ? null : rows.getFirst();
    }
}
