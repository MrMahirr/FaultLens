package com.faultlens.api.repository;

import com.faultlens.api.model.SystemSettings;
import jakarta.persistence.LockModeType;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface SystemSettingsRepository extends JpaRepository<SystemSettings, Long> {

    /** The settings with a row lock: a save writes every column, so two of them must take turns. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM SystemSettings s")
    List<SystemSettings> findAllForUpdate();
}
