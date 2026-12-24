package com.faultlens.api.oauth;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

/** Platform-level repository for {@code user_identities} (no workspace/project scope). */
public interface UserIdentityRepository extends JpaRepository<UserIdentity, Long> {
    Optional<UserIdentity> findByProviderAndSubject(String provider, String subject);

    Optional<UserIdentity> findByUserIdAndProvider(Long userId, String provider);

    List<UserIdentity> findAllByUserIdOrderByCreatedAtAsc(Long userId);

    void deleteByUserIdAndProvider(Long userId, String provider);
}
