package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import com.faultlens.api.security.JwtService;
import com.faultlens.api.service.UserService;
import com.faultlens.common.tenant.TenantScope;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Deleting an account clears its id from its groups. It has to lock them by fingerprint, as a log
 * batch does, or the two can deadlock and the batch or the deletion fails (P11 / 7). The application's
 * role only sees the groups of all projects in the system scope (P11 / 8): without it nothing would be
 * locked, and this test fails.
 */
class AccountDeletionLockIT extends AbstractIntegrationTest {
    @Autowired
    private UserService users;
    private final JdbcTemplate jdbc = ownerJdbc();
    @Autowired
    private JwtService jwt;
    /** The "batch": on the tests' own connection, as the deletion is what is tested here. */
    private final TransactionTemplate transaction =
            new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));

    private final ExecutorService deletion = Executors.newSingleThreadExecutor();
    private TenantFixture tenants;

    @AfterEach
    void cleanUp() {
        deletion.shutdownNow();
        tenants.cleanUp();
    }

    /**
     * The groups are stored against the order of their fingerprints, and in two projects. While a
     * "batch" holds the first fingerprint, the deletion must wait there without holding the second;
     * otherwise the batch, which wants that one next, and the deletion would wait for each other.
     */
    @Test
    void groupsAreLockedInTheOrderOfABatch() throws Exception {
        tenants = new TenantFixture(jdbc, jwt);
        long workspace = tenants.workspace();
        TenantFixture.User leaving = tenants.user("VIEWER");
        long admin = jdbc.queryForObject("select id from users where username = 'admin'", Long.class);
        String run = UUID.randomUUID().toString();
        long second = group(tenants.project(workspace), "b-" + run, "assignee", leaving);
        long first = group(tenants.project(workspace), "a-" + run, "resolved_by", leaving);

        Future<?> deleted = transaction.execute(status -> {
            lock(first);
            int batch = jdbc.queryForObject("select pg_backend_pid()", Integer.class);
            Future<?> running = deletion.submit(() -> users.delete(leaving.id(), admin));
            awaitSomebodyBlockedBy(batch, running);
            assertThatCode(() -> lock(second)).as("the deletion holds the second group").doesNotThrowAnyException();
            return running;
        });
        deleted.get(30, TimeUnit.SECONDS); // rethrows a failed deletion

        String anonymized = "deleted-" + leaving.id();
        assertThat(jdbc.queryForObject("select username from users where id = ? and deleted_at is not null",
                String.class, leaving.id())).isEqualTo(anonymized);
        for (long id : List.of(first, second)) {
            assertThat(jdbc.queryForObject("select coalesce(assignee_user_id, resolved_by_user_id) = ? "
                    + "and coalesce(assignee, resolved_by) = ? from log_groups where id = ?", Boolean.class,
                    leaving.id(), anonymized, id)).as("name scrubbed while keeping FK").isTrue();
        }
    }

    private long group(TenantScope project, String fingerprint, String role, TenantFixture.User user) {
        return jdbc.queryForObject("insert into log_groups (workspace_id, project_id, fingerprint, first_message, severity, "
                        + role + ", " + role + "_user_id) values (?, ?, ?, 'deletion', 'ERROR', ?, ?) returning id", Long.class,
                project.workspaceId(), project.projectId(), fingerprint, user.username(), user.id());
    }

    private void lock(long groupId) {
        jdbc.queryForObject("select id from log_groups where id = ? for update nowait", Long.class, groupId);
    }

    private void awaitSomebodyBlockedBy(int backend, Future<?> running) {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(20));
        while (!Boolean.TRUE.equals(jdbc.queryForObject("select exists (select 1 from pg_stat_activity "
                + "where ? = any(pg_blocking_pids(pid)))", Boolean.class, backend))) {
            assertThat(running).as("the deletion must wait for the batch").isNotDone();
            assertThat(Instant.now()).as("the deletion never waited").isBefore(deadline);
            Thread.onSpinWait();
        }
    }
}
