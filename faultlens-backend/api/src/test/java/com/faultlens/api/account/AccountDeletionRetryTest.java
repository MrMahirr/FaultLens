package com.faultlens.api.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DeadlockLoserDataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.PessimisticLockingFailureException;

/**
 * A clash on the anonymized name runs the whole deleting transaction again a bounded number of
 * times, and transient lock/deadlock failures retry once without advancing the name attempt.
 */
class AccountDeletionRetryTest {

    @Test
    void retriesWithTheNextAttemptNumberUntilTheNameIsFree() {
        List<Integer> attempts = new ArrayList<>();

        String result = AccountDeletionService.retryOnNameClash(3, attempt -> {
            attempts.add(attempt);
            if (attempt < 2) {
                throw new DuplicateKeyException("users_username_key");
            }
            return "deleted";
        });

        assertThat(result).isEqualTo("deleted");
        assertThat(attempts).containsExactly(0, 1, 2);
    }

    @Test
    void givesUpAfterTheLastAttemptAndLeavesOtherFailuresAlone() {
        List<Integer> attempts = new ArrayList<>();
        assertThatThrownBy(() -> AccountDeletionService.retryOnNameClash(2, attempt -> {
            attempts.add(attempt);
            throw new DuplicateKeyException("users_username_key");
        })).isInstanceOf(DuplicateKeyException.class);
        assertThat(attempts).containsExactly(0, 1);

        attempts.clear();
        assertThatThrownBy(() -> AccountDeletionService.retryOnNameClash(3, attempt -> {
            attempts.add(attempt);
            throw new DataIntegrityViolationException("users_pending_email_canonical");
        })).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(attempts).containsExactly(0);
    }

    @Test
    void retriesOnceOnCannotAcquireLockWithoutAdvancingTheNameAttempt() {
        List<Integer> attempts = new ArrayList<>();

        String result = AccountDeletionService.retryOnNameClash(3, attempt -> {
            attempts.add(attempt);
            if (attempts.size() == 1) {
                throw new CannotAcquireLockException("lock wait timeout");
            }
            return "deleted";
        });

        assertThat(result).isEqualTo("deleted");
        assertThat(attempts).containsExactly(0, 0);
    }

    @Test
    void retriesOnceOnDeadlockAndGivesUpOnASecondLockFailure() {
        List<Integer> attempts = new ArrayList<>();

        String result = AccountDeletionService.retryOnNameClash(3, attempt -> {
            attempts.add(attempt);
            if (attempts.size() == 1) {
                throw new DeadlockLoserDataAccessException("deadlock detected", null);
            }
            return "deleted";
        });
        assertThat(result).isEqualTo("deleted");
        assertThat(attempts).containsExactly(0, 0);

        attempts.clear();
        assertThatThrownBy(() -> AccountDeletionService.retryOnNameClash(3, attempt -> {
            attempts.add(attempt);
            throw new DeadlockLoserDataAccessException("deadlock detected", null);
        })).isInstanceOf(DeadlockLoserDataAccessException.class);
        assertThat(attempts).containsExactly(0, 0);
    }

    /**
     * PostgreSQL's 40P01 / 55P03 reach the code as the generic {@link PessimisticLockingFailureException}
     * on some translation paths (SQL-state fallback, Hibernate's PessimisticLockException); those are
     * the same transient lock failures and are retried once as well.
     */
    @Test
    void retriesOnceOnAnyPessimisticLockingFailure() {
        List<Integer> attempts = new ArrayList<>();

        String result = AccountDeletionService.retryOnNameClash(3, attempt -> {
            attempts.add(attempt);
            if (attempts.size() == 1) {
                throw new PessimisticLockingFailureException("could not obtain lock on row");
            }
            return "deleted";
        });

        assertThat(result).isEqualTo("deleted");
        assertThat(attempts).containsExactly(0, 0);
    }
}
