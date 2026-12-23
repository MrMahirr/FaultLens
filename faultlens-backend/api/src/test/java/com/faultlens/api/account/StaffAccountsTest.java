package com.faultlens.api.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faultlens.api.account.AccountCreator.NewAccount;
import com.faultlens.api.model.UserAccount;
import com.faultlens.api.repository.UserAccountRepository;
import com.faultlens.common.exception.ConflictException;
import com.faultlens.common.exception.FaultLensException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.crypto.password.PasswordEncoder;

class StaffAccountsTest {
    private JdbcTemplate jdbc;
    private UserAccountRepository repository;
    private PendingAccountCleaner pendingAccounts;
    private UsernameReservationStore reservations;
    private StaffAccounts staff;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        repository = mock(UserAccountRepository.class);
        pendingAccounts = mock(PendingAccountCleaner.class);
        reservations = mock(UsernameReservationStore.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        when(encoder.encode(any())).thenAnswer(inv -> "hashed:" + inv.getArgument(0));
        when(repository.saveAndFlush(any(UserAccount.class))).thenAnswer(inv -> {
            UserAccount account = inv.getArgument(0);
            account.setId(50L);
            return account;
        });
        when(jdbc.queryForObject(contains("FROM users WHERE (lower(username)"), eq(Boolean.class), any(Object[].class)))
                .thenReturn(false);
        staff = new StaffAccounts(new AccountCreator(jdbc, repository, encoder, pendingAccounts, reservations));
    }

    @Test
    void preparingNormalizesAndChecksLikeRegistration() {
        NewAccount prepared = staff.prepare(" Ayse.Dev ", " AYSE@Corp.Test ", "temporary-1");
        assertThat(prepared).isEqualTo(new NewAccount("ayse.dev", "ayse@corp.test", "hashed:temporary-1"));
        assertThat(staff.prepare("ayse", "  ", "temporary-1").email()).isNull();

        assertThatThrownBy(() -> staff.prepare("support", null, "temporary-1"))
                .extracting("errorCode").isEqualTo("RESERVED_USERNAME");
        assertThatThrownBy(() -> staff.prepare("deleted-9", null, "temporary-1"))
                .extracting("errorCode").isEqualTo("RESERVED_USERNAME");
        assertThatThrownBy(() -> staff.prepare("a@b.c", null, "temporary-1"))
                .extracting("errorCode").isEqualTo("INVALID_USERNAME");
        assertThatThrownBy(() -> staff.prepare("ayse", "ayse@gmaİl.com", "temporary-1"))
                .isInstanceOf(FaultLensException.class).extracting("errorCode").isEqualTo("INVALID_EMAIL");
        assertThatThrownBy(() -> staff.prepare("ayse", null, "short"))
                .extracting("errorCode").isEqualTo("PASSWORD_TOO_SHORT");
    }

    @Test
    void createsAnActiveManagedAccountWithPendingEmailThatMustChangeItsPassword() {
        long id = staff.create(new NewAccount("ayse", "ayse@corp.test", "hash"), 20L);

        assertThat(id).isEqualTo(50L);
        ArgumentCaptor<UserAccount> saved = ArgumentCaptor.forClass(UserAccount.class);
        verify(repository).saveAndFlush(saved.capture());
        UserAccount account = saved.getValue();
        assertThat(account.getManagedByWorkspaceId()).isEqualTo(20L);
        assertThat(account.isMustChangePassword()).isTrue();
        assertThat(account.getActivatedAt()).isNotNull();
        assertThat(account.getEmail()).isNull();
        assertThat(account.getEmailVerifiedAt()).isNull();
        assertThat(account.getPendingEmail()).isEqualTo("ayse@corp.test");
        assertThat(account.getPendingEmailRequestedAt()).isNotNull();
        assertThat(account.isPlatformAdmin()).isFalse();
        assertThat(account.getRole()).isEqualTo("VIEWER");
        assertThat(account.getPassword()).isEqualTo("hash");

        // Under the workspace's lock nobody purges: that is done when the account is prepared.
        verify(pendingAccounts, never()).purgeExpiredPending();
        staff.prepare("ayse", null, "temporary-1");
        verify(pendingAccounts).purgeExpiredPending();
        // Staff creation never locks or reads existing holders of the typed address.
        verify(jdbc, never()).query(contains("FOR UPDATE"), any(RowMapper.class), anyString(), anyString());
    }

    @Test
    void onlyTheUsernameAdvisoryLockIsTakenBecauseEmailGoesToPending() {
        staff.lockNames(new NewAccount("ayse", "ayse@corp.test", "hash"));
        staff.lockNames(new NewAccount("ali", null, "hash"));

        var order = inOrder(jdbc);
        order.verify(jdbc).queryForList(contains("pg_advisory_xact_lock"), eq(String.class), eq("username:ayse"));
        order.verify(jdbc).queryForList(contains("pg_advisory_xact_lock"), eq(String.class), eq("username:ali"));
        verify(jdbc, org.mockito.Mockito.times(2)).queryForList(contains("pg_advisory_xact_lock"), eq(String.class),
                anyString());
    }

    @Test
    void aTakenOrReservedNameIsRefused() {
        when(jdbc.queryForObject(contains("FROM users WHERE (lower(username)"), eq(Boolean.class), eq("taken"), eq("taken"),
                any()))
                .thenReturn(true);
        assertThatThrownBy(() -> staff.create(new NewAccount("taken", null, "hash"), 20L))
                .isInstanceOf(ConflictException.class).extracting("errorCode").isEqualTo("USERNAME_TAKEN");

        when(reservations.isReservedByOther("held", null)).thenReturn(true);
        assertThatThrownBy(() -> staff.create(new NewAccount("held", null, "hash"), 20L))
                .isInstanceOf(ConflictException.class).extracting("errorCode").isEqualTo("USERNAME_TAKEN");
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void typedEmailDoesNotCheckOrRemoveExistingHolders() {
        assertThat(staff.create(new NewAccount("ayse", "taken@corp.test", "hash"), 20L)).isEqualTo(50L);
        verify(jdbc, never()).query(contains("lower(u.email) = lower(?)"), any(RowMapper.class), anyString(), anyString());
        verify(pendingAccounts, never()).deletePendingAndReleaseUsername(anyLong(), anyString());
    }
}
