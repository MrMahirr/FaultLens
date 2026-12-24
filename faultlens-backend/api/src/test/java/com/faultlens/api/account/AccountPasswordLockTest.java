package com.faultlens.api.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.faultlens.api.account.AccountPasswordLock.CheckResult;
import com.faultlens.api.account.AccountPasswordLock.Status;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class AccountPasswordLockTest {
    private JdbcTemplate jdbc;
    private AccountPasswordLock lock;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        lock = new AccountPasswordLock(jdbc);
    }

    @Test
    void returnsMatchedWithFreshFieldsWhenRowIsLiveAndHashMatches() {
        Instant activated = Instant.parse("2026-12-20T10:00:00Z");
        Instant verified = Instant.parse("2026-12-20T10:05:00Z");
        stubRow(7L, "alice", "alice@example.test", "VIEWER", "$2a$10$hash", false, false, activated, verified,
                "en", null, null);

        CheckResult result = lock.lockAndVerifyHash(7L, "$2a$10$hash");

        assertThat(result.status()).isEqualTo(Status.MATCHED);
        assertThat(result.matched()).isTrue();
        assertThat(result.isMissingOrDeleted()).isFalse();
        assertThat(result.user().getId()).isEqualTo(7L);
        assertThat(result.user().getUsername()).isEqualTo("alice");
        assertThat(result.user().getEmail()).isEqualTo("alice@example.test");
        assertThat(result.user().getRole()).isEqualTo("VIEWER");
        assertThat(result.user().getPassword()).isEqualTo("$2a$10$hash");
        assertThat(result.user().getActivatedAt()).isEqualTo(activated);
        assertThat(result.user().getEmailVerifiedAt()).isEqualTo(verified);
        assertThat(result.user().getLocale()).isEqualTo("en");
        assertThat(result.user().getManagedByWorkspaceId()).isNull();
    }

    @Test
    void returnsMissingDeletedAndPasswordChangedAppropriately() {
        when(jdbc.query(contains("FOR NO KEY UPDATE"), any(RowMapper.class), eq(1L))).thenReturn(List.of());
        CheckResult missing = lock.lockAndVerifyHash(1L, "$2a$10$hash");
        assertThat(missing.status()).isEqualTo(Status.MISSING);
        assertThat(missing.isMissingOrDeleted()).isTrue();
        assertThat(missing.matched()).isFalse();
        assertThat(missing.user()).isNull();

        stubRow(2L, "deleted-2", null, "VIEWER", null, false, false, Instant.now(), null, null, null, Instant.now());
        CheckResult deleted = lock.lockAndVerifyHash(2L, "$2a$10$hash");
        assertThat(deleted.status()).isEqualTo(Status.DELETED);
        assertThat(deleted.isMissingOrDeleted()).isTrue();
        assertThat(deleted.matched()).isFalse();

        stubRow(3L, "bob", "bob@example.test", "VIEWER", "$2a$10$new", false, true, Instant.now(), Instant.now(),
                "tr", 5L, null);
        CheckResult changed = lock.lockAndVerifyHash(3L, "$2a$10$old");
        assertThat(changed.status()).isEqualTo(Status.PASSWORD_CHANGED);
        assertThat(changed.matched()).isFalse();
        assertThat(changed.isMissingOrDeleted()).isFalse();
        assertThat(changed.user().getManagedByWorkspaceId()).isEqualTo(5L);

        CheckResult blankVerified = lock.lockAndVerifyHash(3L, " ");
        assertThat(blankVerified.status()).isEqualTo(Status.PASSWORD_CHANGED);
    }

    @SuppressWarnings("unchecked")
    private void stubRow(
            long id, String username, String email, String role, String password, boolean platformAdmin,
            boolean mustChangePassword, Instant activatedAt, Instant emailVerifiedAt, String locale,
            Long managedByWorkspaceId, Instant deletedAt) {
        when(jdbc.query(contains("FOR NO KEY UPDATE"), any(RowMapper.class), eq(id)))
                .thenAnswer(inv -> {
                    RowMapper<?> mapper = inv.getArgument(1);
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getLong("id")).thenReturn(id);
                    when(rs.getString("username")).thenReturn(username);
                    when(rs.getString("email")).thenReturn(email);
                    when(rs.getString("role")).thenReturn(role);
                    when(rs.getString("password")).thenReturn(password);
                    when(rs.getBoolean("platform_admin")).thenReturn(platformAdmin);
                    when(rs.getBoolean("must_change_password")).thenReturn(mustChangePassword);
                    when(rs.getTimestamp("activated_at"))
                            .thenReturn(activatedAt == null ? null : Timestamp.from(activatedAt));
                    when(rs.getTimestamp("email_verified_at"))
                            .thenReturn(emailVerifiedAt == null ? null : Timestamp.from(emailVerifiedAt));
                    when(rs.getString("locale")).thenReturn(locale);
                    when(rs.getObject("managed_by_workspace_id")).thenReturn(managedByWorkspaceId);
                    when(rs.getTimestamp("deleted_at"))
                            .thenReturn(deletedAt == null ? null : Timestamp.from(deletedAt));
                    return List.of(mapper.mapRow(rs, 0));
                });
    }
}
