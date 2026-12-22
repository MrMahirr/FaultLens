package com.faultlens.api.repository;

import com.faultlens.api.model.NotificationSettings;
import java.util.Optional;
import org.springframework.transaction.annotation.Transactional;

/**
 * Persistence boundary for {@link NotificationSettings} rows that encrypts {@code slack_webhook}
 * and {@code webhook_url} on write and decrypts them on read (P11 / 22A).
 */
public interface NotificationSettingsEncryptedRepository {
    @Transactional
    <S extends NotificationSettings> S save(S settings);

    @Transactional(readOnly = true)
    Optional<NotificationSettings> findByUserId(Long userId);
}
