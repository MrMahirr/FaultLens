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
import java.sql.ResultSet;
import java.util.List;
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
    void createsAnActiveManagedAccountThatMustChangeItsPassword() {
        long id = staff.create(new NewAccount("ayse", "ayse@corp.test", "hash"), 20L);

        assertThat(id).isEqualTo(50L);
        ArgumentCaptor<UserAccount> saved = ArgumentCaptor.forClass(UserAccount.class);
        verify(repository).saveAndFlush(saved.capture());
        UserAccount account = saved.getValue();
        assertThat(account.getManagedByWorkspaceId()).isEqualTo(20L);
        assertThat(account.isMustChangePassword()).isTrue();
        assertThat(account.getActivatedAt()).isNotNull();
        assertThat(account.getEmailVerifiedAt()).isNull();
        assertThat(account.isPlatformAdmin()).isFalse();
        assertThat(account.getRole()).isEqualTo("VIEWER");
        assertThat(account.getPassword()).isEqualTo("hash");

        // Under the workspace's lock nobody purges: that is done when the account is prepared.
        verify(pendingAccounts, never()).purgeExpiredPending();
        staff.prepare("ayse", null, "temporary-1");
        verify(pendingAccounts).purgeExpiredPending();
        // Holders of the address are read, never locked: deletions lock live accounts.
        verify(jdbc, never()).query(contains("FOR UPDATE"), any(RowMapper.class), anyString(), anyString());
    }

    @Test
    void theNameLocksAreThoseOfRegistrationUsernameFirst() {
        staff.lockNames(new NewAccount("ayse", "ayse@corp.test", "hash"));
        staff.lockNames(new NewAccount("ali", null, "hash"));

        var order = inOrder(jdbc);
        order.verify(jdbc).queryForList(contains("pg_advisory_xact_lock"), eq(String.class), eq("username:ayse"));
        order.verify(jdbc).queryForList(contains("pg_advisory_xact_lock"), eq(String.class), eq("email:ayse@corp.test"));
        order.verify(jdbc).queryForList(contains("pg_advisory_xact_lock"), eq(String.class), eq("username:ali"));
        verify(jdbc, org.mockito.Mockito.times(3)).queryForList(contains("pg_advisory_xact_lock"), eq(String.class),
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
    void anActiveHolderKeepsItsAddressAndANeverConfirmedRegistrationGivesWay() {
        stubHolders(new Object[] {7L, "someone", true});
        assertThatThrownBy(() -> staff.create(new NewAccount("ayse", "ayse@corp.test", "hash"), 20L))
                .isInstanceOf(ConflictException.class).extracting("errorCode").isEqualTo("EMAIL_TAKEN");
        verify(pendingAccounts, never()).deletePendingAndReleaseUsername(anyLong(), anyString());

        stubHolders(new Object[] {8L, "pending-one", false});
        when(pendingAccounts.tryLock(8L)).thenReturn(true);
        when(pendingAccounts.deletePendingAndReleaseUsername(8L, "pending-one")).thenReturn(true);
        assertThat(staff.create(new NewAccount("ayse", "ayse@corp.test", "hash"), 20L)).isEqualTo(50L);
        verify(pendingAccounts).deletePendingAndReleaseUsername(8L, "pending-one");
    }

    @SuppressWarnings("unchecked")
    private void stubHolders(Object[]... rows) {
        when(jdbc.query(contains("lower(u.email) = lower(?)"), any(RowMapper.class), anyString(), anyString())).thenAnswer(inv -> {
            RowMapper<?> mapper = inv.getArgument(1);
            return List.of(rows).stream().map(row -> {
                try {
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getLong("id")).thenReturn((Long) row[0]);
                    when(rs.getString("username")).thenReturn((String) row[1]);
                    when(rs.getBoolean("active")).thenReturn((Boolean) row[2]);
                    return mapper.mapRow(rs, 0);
                } catch (Exception ex) {
                    throw new RuntimeException(ex);
                }
            }).toList();
        });
    }
}
