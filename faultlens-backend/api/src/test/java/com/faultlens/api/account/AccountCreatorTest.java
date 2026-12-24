package com.faultlens.api.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faultlens.api.account.AccountCreator.NewAccount;
import com.faultlens.api.model.UserAccount;
import com.faultlens.api.repository.UserAccountRepository;
import com.faultlens.common.exception.ConflictException;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.crypto.password.PasswordEncoder;

/** What {@link StaffAccountsTest} does not show: the account of somebody who was invited, and the holder check. */
class AccountCreatorTest {
    private static final NewAccount AYSE = new NewAccount("ayse", "ayse@corp.test", "hash");

    private JdbcTemplate jdbc;
    private UserAccountRepository repository;
    private PendingAccountCleaner pendingAccounts;
    private AccountCreator accounts;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        repository = mock(UserAccountRepository.class);
        pendingAccounts = mock(PendingAccountCleaner.class);
        when(repository.saveAndFlush(any(UserAccount.class))).thenAnswer(inv -> inv.getArgument(0));
        accounts = new AccountCreator(jdbc, repository, mock(PasswordEncoder.class), pendingAccounts,
                mock(UsernameReservationStore.class));
    }

    @Test
    void withoutAKindTheAccountIsActiveUnmanagedAndWithoutAnyRight() {
        accounts.create(AYSE, kind -> { });

        UserAccount saved = saved();
        assertThat(saved.getActivatedAt()).isNotNull();
        assertThat(saved.getEmailVerifiedAt()).isNull();
        assertThat(saved.getManagedByWorkspaceId()).isNull();
        assertThat(saved.isMustChangePassword()).isFalse();
        assertThat(saved.isPlatformAdmin()).isFalse();
        assertThat(saved.getRole()).isEqualTo("VIEWER");
        assertThat(saved.getLocale()).isNull();
    }

    @Test
    void theKindAddsWhatTheWorkspaceKnows() {
        Instant now = Instant.now();
        accounts.create(AYSE, kind -> kind.emailVerifiedAt(now).locale("tr"));

        assertThat(saved().getEmailVerifiedAt()).isEqualTo(now);
        assertThat(saved().getLocale()).isEqualTo("tr");
    }

    /** The registration that gives way must not hold the name either: usually the same person chose both. */
    @Test
    void theNameOfTheRegistrationThatGivesWayIsFree() {
        stubHolder(8L, "ayse", false);
        when(pendingAccounts.tryLock(8L)).thenReturn(true);
        when(pendingAccounts.deletePendingAndReleaseUsername(8L, "ayse")).thenReturn(true);

        accounts.create(AYSE, kind -> { });

        ArgumentCaptor<Object> ids = ArgumentCaptor.forClass(Object.class);
        verify(jdbc).queryForObject(contains("FROM users WHERE (lower(username)"), eq(Boolean.class), eq("ayse"), eq("ayse"),
                ids.capture());
        assertThat((Long[]) ids.getValue()).containsExactly(8L);
        verify(pendingAccounts).deletePendingAndReleaseUsername(8L, "ayse");
    }

    /** It was activated between the read and the conditional delete: then it keeps its address. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aRegistrationConfirmedMeanwhileKeepsItsAddress(boolean free) {
        stubHolder(8L, "other", false, true);
        when(pendingAccounts.tryLock(8L)).thenReturn(free);

        assertThatThrownBy(() -> accounts.create(AYSE, kind -> { }))
                .isInstanceOf(ConflictException.class).extracting("errorCode").isEqualTo("EMAIL_TAKEN");
        verify(repository, never()).saveAndFlush(any());
    }

    /** Deleting it would wait for whoever has the row, under the workspace's lock; a retry finds out how it ended. */
    @Test
    void aRegistrationSomebodyIsBusyWithIsNotTouched() {
        stubHolder(8L, "other", false);

        assertThatThrownBy(() -> accounts.create(AYSE, kind -> { }))
                .isInstanceOf(ConflictException.class).extracting("errorCode").isEqualTo("CONCURRENT_CHANGE");
        verify(pendingAccounts, never()).deletePendingAndReleaseUsername(anyLong(), anyString());
    }

    @Test
    void anAddressIsHeldByAnActiveAccountOnly() {
        assertThat(accounts.isAddressHeld("ayse@corp.test")).isFalse();
        stubHolder(8L, "ayse", false);
        assertThat(accounts.isAddressHeld("ayse@corp.test")).isFalse();
        stubHolder(8L, "ayse", true);
        assertThat(accounts.isAddressHeld("ayse@corp.test")).isTrue();
        assertThat(accounts.isAddressHeld(null)).isFalse();
    }

    private UserAccount saved() {
        ArgumentCaptor<UserAccount> account = ArgumentCaptor.forClass(UserAccount.class);
        verify(repository).saveAndFlush(account.capture());
        return account.getValue();
    }

    @SuppressWarnings("unchecked")
    private void stubHolder(long id, String username, Boolean... activeAtEachRead) {
        Iterator<Boolean> reads = List.of(activeAtEachRead).iterator();
        AtomicBoolean active = new AtomicBoolean();
        when(jdbc.query(contains("lower(u.email) = lower(?)"), any(RowMapper.class), anyString(), anyString()))
                .thenAnswer(inv -> {
                    if (reads.hasNext()) {
                        active.set(reads.next());
                    }
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getLong("id")).thenReturn(id);
                    when(rs.getString("username")).thenReturn(username);
                    when(rs.getBoolean("active")).thenReturn(active.get());
                    return List.of(((RowMapper<?>) inv.getArgument(1)).mapRow(rs, 0));
                });
    }
}
