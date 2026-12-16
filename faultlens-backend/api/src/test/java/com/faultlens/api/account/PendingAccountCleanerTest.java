package com.faultlens.api.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Verifies {@link PendingAccountCleaner} defers Redis username reservation release until after
 * transaction commit so rolled-back transactions never drop live reservations.
 */
class PendingAccountCleanerTest {
    private JdbcTemplate jdbc;
    private UsernameReservationStore reservations;
    private PendingAccountCleaner cleaner;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        PendingAccountPolicy policy = mock(PendingAccountPolicy.class);
        reservations = mock(UsernameReservationStore.class);
        cleaner = new PendingAccountCleaner(jdbc, policy, reservations);
    }

    @AfterEach
    void cleanUpSync() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void releasesUsernameReservationOnlyAfterCommit() {
        when(jdbc.update(anyString(), anyLong())).thenReturn(1);
        TransactionSynchronizationManager.initSynchronization();

        boolean deleted = cleaner.deletePendingAndReleaseUsername(42L, "pending-user");

        assertThat(deleted).isTrue();
        verify(reservations, never()).release(anyString());

        for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
            sync.afterCommit();
        }
        verify(reservations).release("pending-user");
    }

    @Test
    void doesNotReleaseUsernameReservationOnRollback() {
        when(jdbc.update(anyString(), anyLong())).thenReturn(1);
        TransactionSynchronizationManager.initSynchronization();

        boolean deleted = cleaner.deletePendingAndReleaseUsername(42L, "pending-user");

        assertThat(deleted).isTrue();
        for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
            sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
        }
        verify(reservations, never()).release(anyString());
    }
}
