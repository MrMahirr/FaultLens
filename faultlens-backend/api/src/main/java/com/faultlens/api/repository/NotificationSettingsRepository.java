package com.faultlens.api.repository;

import com.faultlens.api.model.NotificationSettings;
import org.springframework.data.repository.Repository;

/**
 * Only the encrypting methods are exposed: a plain JpaRepository would offer saveAll, findById and
 * friends that bypass {@link NotificationSettingsEncryptedRepository} and read or write ciphertext
 * as if it were plain text (P11 / 22A).
 */
public interface NotificationSettingsRepository
        extends Repository<NotificationSettings, Long>, NotificationSettingsEncryptedRepository {
}
