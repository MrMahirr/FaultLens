package com.faultlens.api.repository;

import com.faultlens.api.model.UserAccount;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserAccountRepository extends JpaRepository<UserAccount, Long> {
    /**
     * Finds a user account by exact username.
     */
    Optional<UserAccount> findByUsername(String username);

    /**
     * Finds a user account by case-insensitive username (uses {@code idx_users_username_lower}).
     */
    @Query("SELECT u FROM UserAccount u WHERE LOWER(u.username) = LOWER(:username)")
    Optional<UserAccount> findByUsernameIgnoreCase(@Param("username") String username);

    /**
     * Finds a user account by case-insensitive email (uses {@code idx_users_email_lower}).
     */
    @Query("SELECT u FROM UserAccount u WHERE u.email IS NOT NULL AND LOWER(u.email) = LOWER(:email)")
    Optional<UserAccount> findByEmailIgnoreCase(@Param("email") String email);

    /**
     * Finds and row-locks any accounts matching {@code email} by case-insensitive e-mail or legacy
     * username (uses {@code idx_users_email_lower} and {@code idx_users_username_lower}), ordered
     * by id so concurrent locks stay deadlock-free.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT u FROM UserAccount u "
            + "WHERE (u.email IS NOT NULL AND LOWER(u.email) = LOWER(:email)) "
            + "OR LOWER(u.username) = LOWER(:email) ORDER BY u.id ASC")
    List<UserAccount> findAndLockByEmailOrLegacyUsername(@Param("email") String email);

    /** Loads the account with a row lock so concurrent self-service edits are serialized. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT u FROM UserAccount u WHERE u.id = :id")
    Optional<UserAccount> findByIdForUpdate(@Param("id") Long id);

    List<UserAccount> findAllByDeletedAtIsNullOrderByUsernameAsc();

    long countByRoleAndDeletedAtIsNull(String role);

    boolean existsByPlatformAdminTrueAndDeletedAtIsNull();
}
