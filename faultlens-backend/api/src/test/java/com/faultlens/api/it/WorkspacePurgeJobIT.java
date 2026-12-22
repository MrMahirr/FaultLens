package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.faultlens.api.account.AccountDeletionService;
import com.faultlens.api.account.AuthTokenService;
import com.faultlens.api.it.TenantFixture.ProjectData;
import com.faultlens.api.it.TenantFixture.User;
import com.faultlens.api.security.JwtService;
import com.faultlens.api.workspace.DefaultWorkspaceMembership;
import com.faultlens.api.workspace.WorkspacePurgeJob;
import com.faultlens.api.workspace.WorkspacePurgeJob.PurgeSummary;
import com.faultlens.api.workspace.WorkspaceService;
import com.faultlens.common.exception.ResourceNotFoundException;
import com.faultlens.common.tenant.TenantScope;
import java.sql.Connection;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

/**
 * Permanent purge of expired soft-deleted workspaces, soft-deleted projects in live workspaces,
 * orphaned company staff accounts, and old unaccepted invitations (P11 / 23).
 *
 * <p>Dynamically queries {@code information_schema.columns} for every table with
 * {@code workspace_id} or {@code project_id} so any table added by a later migration is verified
 * automatically.
 */
class WorkspacePurgeJobIT extends AbstractIntegrationTest {
    @Autowired
    private WorkspacePurgeJob purgeJob;
    @Autowired
    private WorkspaceService workspaceService;
    @Autowired
    @Qualifier("maintenance")
    private DataSource maintenanceDataSource;
    @Autowired
    private AccountDeletionService accountDeletion;
    @Autowired
    private JwtService jwt;

    private final JdbcTemplate owner = ownerJdbc();
    private final List<Long> cleanupWorkspaces = new ArrayList<>();
    private final List<Long> cleanupUsers = new ArrayList<>();
    private TenantFixture tenants;

    @BeforeEach
    void setUp() {
        tenants = new TenantFixture(owner, jwt);
    }

    @AfterEach
    void cleanUp() {
        for (Long wsId : cleanupWorkspaces) {
            owner.update("UPDATE users SET managed_by_workspace_id = NULL WHERE managed_by_workspace_id = ?", wsId);
            for (String table : TenantFixture.PROJECT_TABLES.reversed()) {
                owner.update("DELETE FROM " + table + " WHERE workspace_id = ?", wsId);
            }
            owner.update("DELETE FROM projects WHERE workspace_id = ?", wsId);
            owner.update("DELETE FROM workspaces WHERE id = ?", wsId);
        }
        cleanupWorkspaces.clear();
        for (Long userId : cleanupUsers) {
            owner.update("DELETE FROM users WHERE id = ?", userId);
        }
        cleanupUsers.clear();
        tenants.cleanUp();
    }

    @Test
    void purgesEveryRowOfExpiredWorkspaceAcrossAllTablesWhileLeavingOtherWorkspacesUntouched() {
        // 1. Expired soft-deleted workspace with full data across every table & multiple log partitions.
        long expiredWs = createWorkspace();
        TenantScope expiredProject1 = tenants.project(expiredWs);
        TenantScope expiredProject2 = tenants.project(expiredWs);
        User expiredOwner = tenants.workspaceMember(expiredWs, "OWNER");
        tenants.projectMember(expiredProject1, "EDITOR");
        tenants.seedProjectData(expiredProject1, expiredOwner.id(), expiredOwner.username());
        ProjectData p2Data = tenants.seedProjectData(expiredProject2, expiredOwner.id(), expiredOwner.username());
        // Add a log_entries row in log_entries_default (old timestamp) and a merged log_group.
        owner.update("INSERT INTO log_entries (workspace_id, project_id, message, severity, timestamp) "
                + "VALUES (?, ?, 'default-part', 'INFO', '2001-01-01 00:00:00+00')", expiredWs, expiredProject2.projectId());
        owner.update("INSERT INTO log_groups (workspace_id, project_id, fingerprint, first_message, severity, merged_into_id) "
                + "VALUES (?, ?, ?, 'merged', 'ERROR', ?)",
                expiredWs, expiredProject2.projectId(), "fp-" + UUID.randomUUID(), p2Data.group());
        tenants.invitation(expiredWs, expiredOwner);
        owner.update("INSERT INTO workspace_quota_notices (workspace_id, day, threshold) VALUES (?, ?, 80)",
                expiredWs, LocalDate.now(ZoneOffset.UTC));
        markWorkspaceDeleted(expiredWs, Instant.now().minus(Duration.ofDays(31)), Instant.now().minus(Duration.ofDays(1)));

        // Non-vacuous coverage guard: fail if information_schema lists any table the seeder did not populate.
        List<String> workspaceTables = tablesWithColumn("workspace_id");
        List<String> projectTables = tablesWithColumn("project_id");
        assertThat(workspaceTables).isNotEmpty();
        assertThat(projectTables).isNotEmpty();
        for (String table : workspaceTables) {
            assertThat(owner.queryForObject("SELECT count(*) FROM " + table + " WHERE workspace_id = ?",
                    Long.class, expiredWs))
                    .as("seeder must populate %s before purge so dynamic coverage is non-vacuous", table)
                    .isPositive();
        }
        for (String table : projectTables) {
            assertThat(owner.queryForObject("SELECT count(*) FROM " + table + " WHERE project_id IN (?, ?)",
                    Long.class, expiredProject1.projectId(), expiredProject2.projectId()))
                    .as("seeder must populate %s before purge so dynamic coverage is non-vacuous", table)
                    .isPositive();
        }

        // 2. Live workspace with full data (must remain completely untouched).
        long liveWs = createWorkspace();
        TenantScope liveProject = tenants.project(liveWs);
        User liveOwner = tenants.workspaceMember(liveWs, "OWNER");
        tenants.seedProjectData(liveProject, liveOwner.id(), liveOwner.username());
        Map<String, String> liveSnapshotBefore = tenants.snapshotProject(liveProject);

        // 3. Soft-deleted workspace still inside its 30-day restore window (must remain untouched).
        long recentDeletedWs = createWorkspace();
        TenantScope recentProject = tenants.project(recentDeletedWs);
        User recentOwner = tenants.workspaceMember(recentDeletedWs, "OWNER");
        tenants.seedProjectData(recentProject, recentOwner.id(), recentOwner.username());
        markWorkspaceDeleted(recentDeletedWs, Instant.now().minus(Duration.ofDays(5)),
                Instant.now().plus(Duration.ofDays(25)));
        Map<String, String> recentSnapshotBefore = tenants.snapshotProject(recentProject);

        PurgeSummary summary = purgeJob.runPurge();

        assertThat(summary.workspacesPurged()).isGreaterThanOrEqualTo(1);
        assertThat(summary.failures()).isZero();

        // Dynamically assert 0 rows in EVERY public base/partitioned table that has workspace_id or project_id.
        assertThat(owner.queryForObject("SELECT count(*) FROM workspaces WHERE id = ?", Long.class, expiredWs))
                .as("workspaces row").isZero();
        for (String table : workspaceTables) {
            assertThat(owner.queryForObject("SELECT count(*) FROM " + table + " WHERE workspace_id = ?",
                    Long.class, expiredWs))
                    .as("remaining rows for purged workspace %d in %s", expiredWs, table).isZero();
        }
        for (String table : projectTables) {
            assertThat(owner.queryForObject("SELECT count(*) FROM " + table + " WHERE project_id IN (?, ?)",
                    Long.class, expiredProject1.projectId(), expiredProject2.projectId()))
                    .as("remaining rows for purged projects in %s", table).isZero();
        }

        // Other workspaces (live and within-window soft-deleted) are untouched.
        assertThat(tenants.snapshotProject(liveProject)).isEqualTo(liveSnapshotBefore);
        assertThat(tenants.snapshotProject(recentProject)).isEqualTo(recentSnapshotBefore);
        assertThat(owner.queryForObject("SELECT count(*) FROM workspaces WHERE id IN (?, ?)",
                Long.class, liveWs, recentDeletedWs)).isEqualTo(2L);
    }

    @Test
    void chunksLargeDeletesWithSmallBatchSize() {
        long expiredWs = createWorkspace();
        TenantScope project = tenants.project(expiredWs);
        User wsOwner = tenants.workspaceMember(expiredWs, "OWNER");
        ProjectData seeded = tenants.seedProjectData(project, wsOwner.id(), wsOwner.username());
        for (int i = 0; i < 10; i++) {
            owner.update("INSERT INTO log_entries (workspace_id, project_id, message, severity, timestamp) "
                    + "VALUES (?, ?, ?, 'ERROR', now())", expiredWs, project.projectId(), "batch-now-" + i);
            owner.update("INSERT INTO log_entries (workspace_id, project_id, message, severity, timestamp) "
                    + "VALUES (?, ?, ?, 'WARN', '2001-01-01 00:00:00+00')", expiredWs, project.projectId(), "batch-old-" + i);
            owner.update("INSERT INTO log_groups (workspace_id, project_id, fingerprint, first_message, severity, merged_into_id) "
                    + "VALUES (?, ?, ?, 'merged', 'ERROR', ?)",
                    expiredWs, project.projectId(), "fp-chunk-" + i + "-" + UUID.randomUUID(), seeded.group());
            owner.update("INSERT INTO alarms (workspace_id, project_id, rule_name, severity, status, triggered_at) "
                    + "VALUES (?, ?, 'chunk-alarm', 'ERROR', 'ACTIVE', now())", expiredWs, project.projectId());
        }
        markWorkspaceDeleted(expiredWs, Instant.now().minus(Duration.ofDays(31)), Instant.now().minus(Duration.ofDays(1)));

        AtomicInteger entryChunks = new AtomicInteger();
        WorkspacePurgeJob smallBatchJob = new WorkspacePurgeJob(
                maintenanceDataSource, accountDeletion, 30, 3, 30, Clock.systemUTC()) {
            @Override
            protected int deletePartitionChunk(String partition, String scopeColumn, long scopeId, int limit) {
                int deleted = super.deletePartitionChunk(partition, scopeColumn, scopeId, limit);
                if (deleted > 0) {
                    entryChunks.incrementAndGet();
                }
                return deleted;
            }
        };

        PurgeSummary summary = smallBatchJob.runPurge();

        assertThat(summary.workspacesPurged()).isGreaterThanOrEqualTo(1);
        assertThat(summary.failures()).isZero();
        assertThat(entryChunks.get()).as("must split deletes across multiple batches of 3").isGreaterThanOrEqualTo(6);
        assertThat(owner.queryForObject("SELECT count(*) FROM workspaces WHERE id = ?", Long.class, expiredWs)).isZero();
        assertThat(owner.queryForObject("SELECT count(*) FROM log_entries WHERE workspace_id = ?",
                Long.class, expiredWs)).isZero();
        assertThat(owner.queryForObject("SELECT count(*) FROM log_groups WHERE workspace_id = ?",
                Long.class, expiredWs)).isZero();
    }

    @Test
    void interruptedPurgeResumesAndOneFailingWorkspaceDoesNotBlockOthers() {
        long failingWs = createWorkspace();
        TenantScope failingProject = tenants.project(failingWs);
        User failingOwner = tenants.workspaceMember(failingWs, "OWNER");
        tenants.seedProjectData(failingProject, failingOwner.id(), failingOwner.username());
        for (int i = 0; i < 6; i++) {
            owner.update("INSERT INTO alarms (workspace_id, project_id, rule_name, severity, status, triggered_at) "
                    + "VALUES (?, ?, 'resume-alarm', 'ERROR', 'ACTIVE', now())", failingWs, failingProject.projectId());
        }
        markWorkspaceDeleted(failingWs, Instant.now().minus(Duration.ofDays(31)), Instant.now().minus(Duration.ofDays(1)));

        long healthyWs = createWorkspace();
        TenantScope healthyProject = tenants.project(healthyWs);
        User healthyOwner = tenants.workspaceMember(healthyWs, "OWNER");
        tenants.seedProjectData(healthyProject, healthyOwner.id(), healthyOwner.username());
        markWorkspaceDeleted(healthyWs, Instant.now().minus(Duration.ofDays(31)), Instant.now().minus(Duration.ofDays(1)));

        AtomicInteger alarmBatchesForFailing = new AtomicInteger();
        WorkspacePurgeJob flakyJob = new WorkspacePurgeJob(
                maintenanceDataSource, accountDeletion, 30, 2, 30, Clock.systemUTC()) {
            @Override
            protected int deleteTableChunk(String table, String scopeColumn, long scopeId, int limit) {
                if ("alarms".equals(table) && scopeId == failingProject.projectId()
                        && alarmBatchesForFailing.incrementAndGet() == 2) {
                    throw new IllegalStateException("simulated interruption after batch 1");
                }
                return super.deleteTableChunk(table, scopeColumn, scopeId, limit);
            }
        };

        // First run: failingWs fails after committing batch 1, while healthyWs still completes.
        PurgeSummary first = flakyJob.runPurge();
        assertThat(first.failures()).isEqualTo(1);
        assertThat(first.workspacesPurged()).isGreaterThanOrEqualTo(1);
        assertThat(owner.queryForObject("SELECT count(*) FROM workspaces WHERE id = ?", Long.class, healthyWs))
                .as("other expired workspace was not blocked").isZero();
        assertThat(owner.queryForObject("SELECT count(*) FROM workspaces WHERE id = ?", Long.class, failingWs))
                .as("interrupted workspace stays for resume").isEqualTo(1L);
        assertThat(owner.queryForObject("SELECT count(*) FROM alarms WHERE workspace_id = ?", Long.class, failingWs))
                .as("batch 1 committed before failure").isEqualTo(5L);

        // Second run: resumes cleanly and finishes purging failingWs.
        PurgeSummary second = flakyJob.runPurge();
        assertThat(second.failures()).isZero();
        assertThat(second.workspacesPurged()).isEqualTo(1);
        assertThat(owner.queryForObject("SELECT count(*) FROM workspaces WHERE id = ?", Long.class, failingWs)).isZero();
        assertThat(owner.queryForObject("SELECT count(*) FROM alarms WHERE workspace_id = ?", Long.class, failingWs)).isZero();
    }

    @Test
    void restoreWinningWorkspaceRowLockPreventsPurgeFromTouchingData() throws Exception {
        long ws = createWorkspace();
        TenantScope project = tenants.project(ws);
        User wsOwner = tenants.workspaceMember(ws, "OWNER");
        tenants.seedProjectData(project, wsOwner.id(), wsOwner.username());
        Instant deletedAt = Instant.now().minus(Duration.ofDays(30));
        // Still valid for restore (now + 30s), while purge runs with a clock slightly ahead (now + 60s).
        Instant purgeAfter = Instant.now().plus(Duration.ofSeconds(30));
        markWorkspaceDeleted(ws, deletedAt, purgeAfter);
        Map<String, String> snapshotBefore = tenants.snapshotProject(project);

        WorkspacePurgeJob slightlyAheadPurge = new WorkspacePurgeJob(
                maintenanceDataSource, accountDeletion, 30, 100, 30,
                Clock.fixed(Instant.now().plus(Duration.ofSeconds(60)), ZoneOffset.UTC));

        // Hold FOR UPDATE on the workspace row to serialize: restore wins first and clears deleted_at;
        // purge waiting on the same row lock then sees deleted_at IS NULL and aborts without deleting anything.
        CompletableFuture<PurgeSummary> purgeFuture;
        try (Connection holder = owner.getDataSource().getConnection(); Statement sql = holder.createStatement()) {
            holder.setAutoCommit(false);
            sql.execute("SELECT 1 FROM workspaces WHERE id = " + ws + " FOR UPDATE");

            purgeFuture = CompletableFuture.supplyAsync(slightlyAheadPurge::runPurge);
            awaitWaitingLock();

            // Simulate restore winning the row lock before purge proceeds.
            sql.execute("UPDATE workspaces SET deleted_at = NULL, purge_after = NULL WHERE id = " + ws);
            holder.commit();
        }

        PurgeSummary summary = purgeFuture.get(30, TimeUnit.SECONDS);
        assertThat(summary.workspacesPurged()).isZero();
        assertThat(summary.failures()).isZero();
        assertThat(owner.queryForObject("SELECT deleted_at IS NULL FROM workspaces WHERE id = ?", Boolean.class, ws))
                .isTrue();
        assertThat(tenants.snapshotProject(project)).isEqualTo(snapshotBefore);
    }

    @Test
    void restoreLosingToPurgeReturns404() throws Exception {
        long ws = createWorkspace();
        TenantScope project = tenants.project(ws);
        User wsOwner = tenants.workspaceMember(ws, "OWNER");
        tenants.seedProjectData(project, wsOwner.id(), wsOwner.username());
        // Within window until purge seals purge_after under the workspace FOR UPDATE lock.
        markWorkspaceDeleted(ws, Instant.now().minus(Duration.ofDays(30)), Instant.now().plus(Duration.ofMinutes(5)));

        CompletableFuture<ResponseEntity<JsonNode>> restoreFuture;
        try (Connection holder = owner.getDataSource().getConnection(); Statement sql = holder.createStatement()) {
            holder.setAutoCommit(false);
            sql.execute("SELECT 1 FROM workspaces WHERE id = " + ws + " FOR UPDATE");

            // HTTP restore waits on the exact same FOR UPDATE row lock as purge.
            restoreFuture = CompletableFuture.supplyAsync(() -> exchange(
                    HttpMethod.POST, "/api/v1/workspaces/" + ws + "/restore", wsOwner.token(), null));
            awaitWaitingLock();

            // Purge wins the lock first and seals purge_after before deleted_at.
            sql.execute("UPDATE workspaces SET purge_after = deleted_at - INTERVAL '1 second' WHERE id = " + ws);
            holder.commit();
        }

        ResponseEntity<JsonNode> restore = restoreFuture.get(30, TimeUnit.SECONDS);
        assertThat(restore.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(restore.getBody().at("/error/code").asText()).isEqualTo("WORKSPACE_NOT_FOUND");

        PurgeSummary summary = purgeJob.runPurge();
        assertThat(summary.workspacesPurged()).isGreaterThanOrEqualTo(1);
        assertThat(owner.queryForObject("SELECT count(*) FROM workspaces WHERE id = ?", Long.class, ws)).isZero();
    }

    @Test
    void realRestoreVsPurgeRaceProducesExactlyOneOutcome() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 6; round++) {
                long ws = createWorkspace();
                TenantScope project = tenants.project(ws);
                User wsOwner = tenants.workspaceMember(ws, "OWNER");
                tenants.seedProjectData(project, wsOwner.id(), wsOwner.username());
                Map<String, String> snapshotBefore = tenants.snapshotProject(project);

                Instant now = Instant.now();
                // Valid for WorkspaceService.restore (now + 30s) and expired for slightlyAheadPurge (now + 60s).
                markWorkspaceDeleted(ws, now.minus(Duration.ofDays(30)), now.plus(Duration.ofSeconds(30)));

                WorkspacePurgeJob slightlyAheadPurge = new WorkspacePurgeJob(
                        maintenanceDataSource, accountDeletion, 30, 10, 30,
                        Clock.fixed(now.plus(Duration.ofSeconds(60)), ZoneOffset.UTC));

                CountDownLatch ready = new CountDownLatch(2);
                CountDownLatch start = new CountDownLatch(1);
                CompletableFuture<Boolean> restoreFuture = CompletableFuture.supplyAsync(() -> {
                    ready.countDown();
                    awaitLatch(start);
                    try {
                        workspaceService.restore(wsOwner.id(), ws);
                        return true;
                    } catch (ResourceNotFoundException ex) {
                        assertThat(ex.getErrorCode()).isEqualTo("WORKSPACE_NOT_FOUND");
                        return false;
                    }
                }, pool);
                CompletableFuture<PurgeSummary> purgeFuture = CompletableFuture.supplyAsync(() -> {
                    ready.countDown();
                    awaitLatch(start);
                    return slightlyAheadPurge.runPurge();
                }, pool);

                assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
                start.countDown();

                boolean restored = restoreFuture.get(30, TimeUnit.SECONDS);
                PurgeSummary summary = purgeFuture.get(30, TimeUnit.SECONDS);
                assertThat(summary.failures()).as("round %d failures", round).isZero();

                if (restored) {
                    assertThat(summary.workspacesPurged()).as("round %d: purge must not delete restored workspace", round)
                            .isZero();
                    assertThat(owner.queryForObject(
                            "SELECT deleted_at IS NULL AND purge_after IS NULL FROM workspaces WHERE id = ?",
                            Boolean.class, ws)).as("round %d: workspace live", round).isTrue();
                    assertThat(tenants.snapshotProject(project))
                            .as("round %d: all project rows preserved", round).isEqualTo(snapshotBefore);
                } else {
                    assertThat(summary.workspacesPurged()).as("round %d: purge must win if restore got 404", round)
                            .isEqualTo(1);
                    assertThat(owner.queryForObject("SELECT count(*) FROM workspaces WHERE id = ?", Long.class, ws))
                            .as("round %d: workspace removed", round).isZero();
                    assertThat(owner.queryForObject("SELECT count(*) FROM log_entries WHERE workspace_id = ?",
                            Long.class, ws)).as("round %d: entries removed", round).isZero();
                    assertThat(owner.queryForObject("SELECT count(*) FROM log_groups WHERE workspace_id = ?",
                            Long.class, ws)).as("round %d: groups removed", round).isZero();
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void neverPurgesDefaultWorkspaceOrDefaultProjectEvenIfMarkedDeleted() {
        try {
            owner.update("UPDATE projects SET deleted_at = now() - interval '60 days' WHERE id = ?",
                    DefaultWorkspaceMembership.DEFAULT_PROJECT_ID);
            PurgeSummary projectPass = purgeJob.runPurge();
            assertThat(projectPass.failures()).isZero();
            assertThat(owner.queryForObject("SELECT count(*) FROM projects WHERE id = ?",
                    Long.class, DefaultWorkspaceMembership.DEFAULT_PROJECT_ID))
                    .as("default project must never be purged").isEqualTo(1L);
            owner.update("UPDATE projects SET deleted_at = NULL WHERE id = ?",
                    DefaultWorkspaceMembership.DEFAULT_PROJECT_ID);

            owner.update("UPDATE workspaces SET deleted_at = now() - interval '60 days', "
                    + "purge_after = now() - interval '30 days' WHERE id = ?",
                    DefaultWorkspaceMembership.DEFAULT_WORKSPACE_ID);
            PurgeSummary workspacePass = purgeJob.runPurge();
            assertThat(workspacePass.failures()).isZero();
            assertThat(owner.queryForObject("SELECT count(*) FROM workspaces WHERE id = ?",
                    Long.class, DefaultWorkspaceMembership.DEFAULT_WORKSPACE_ID))
                    .as("default workspace must never be purged").isEqualTo(1L);
            assertThat(owner.queryForObject("SELECT count(*) FROM projects WHERE id = ?",
                    Long.class, DefaultWorkspaceMembership.DEFAULT_PROJECT_ID)).isEqualTo(1L);
        } finally {
            owner.update("UPDATE workspaces SET deleted_at = NULL, purge_after = NULL WHERE id = ?",
                    DefaultWorkspaceMembership.DEFAULT_WORKSPACE_ID);
            owner.update("UPDATE projects SET deleted_at = NULL WHERE id = ?",
                    DefaultWorkspaceMembership.DEFAULT_PROJECT_ID);
        }
    }

    @Test
    void workspacePurgeRecordsJoinedByInvitationDurablyBeforeDeletingAcceptedInvitations() {
        long expiredWs = createWorkspace();
        tenants.project(expiredWs);
        User wsOwner = tenants.workspaceMember(expiredWs, "OWNER");
        User invitedMember = tenants.workspaceMember(expiredWs, "MEMBER");
        insertInvitation(expiredWs, wsOwner.id(), "durable-" + UUID.randomUUID() + "@corp.test",
                Instant.now().minus(Duration.ofDays(40)), Instant.now().minus(Duration.ofDays(45)),
                invitedMember.id(), null);
        // Simulate a row where joined_by_invitation was not yet set; purge must backfill it before
        // deleting workspace_invitations.
        owner.update("UPDATE users SET joined_by_invitation = false WHERE id = ?", invitedMember.id());
        markWorkspaceDeleted(expiredWs, Instant.now().minus(Duration.ofDays(31)),
                Instant.now().minus(Duration.ofDays(1)));

        PurgeSummary summary = purgeJob.runPurge();

        assertThat(summary.workspacesPurged()).isGreaterThanOrEqualTo(1);
        assertThat(summary.failures()).isZero();
        assertThat(owner.queryForObject("SELECT count(*) FROM workspace_invitations WHERE workspace_id = ?",
                Long.class, expiredWs)).isZero();
        assertThat(owner.queryForObject("SELECT joined_by_invitation FROM users WHERE id = ?",
                Boolean.class, invitedMember.id())).isTrue();

        ResponseEntity<JsonNode> roleChanged = exchange(HttpMethod.PUT,
                "/api/v1/platform/users/" + invitedMember.id() + "/role", adminToken(), Map.of("role", "EDITOR"));
        assertThat(roleChanged.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(owner.queryForObject("SELECT managed_by_workspace_id FROM users WHERE id = ?",
                Long.class, invitedMember.id()))
                .as("durable joined_by_invitation flag kept the account unmanaged after workspace purge").isNull();
    }

    @Test
    void purgesSoftDeletedProjectsInLiveWorkspacesWithoutTouchingLiveSiblings() {
        long liveWs = createWorkspace();
        TenantScope liveProject = tenants.project(liveWs);
        TenantScope expiredProject = tenants.project(liveWs);
        TenantScope recentDeletedProject = tenants.project(liveWs);
        User wsOwner = tenants.workspaceMember(liveWs, "OWNER");
        tenants.seedProjectData(liveProject, wsOwner.id(), wsOwner.username());
        tenants.seedProjectData(expiredProject, wsOwner.id(), wsOwner.username());
        tenants.seedProjectData(recentDeletedProject, wsOwner.id(), wsOwner.username());
        tenants.joinProject(tenants.user("VIEWER"), expiredProject, "VIEWER");
        owner.update("UPDATE projects SET deleted_at = now() - interval '31 days' WHERE id = ?",
                expiredProject.projectId());
        owner.update("UPDATE projects SET deleted_at = now() - interval '5 days' WHERE id = ?",
                recentDeletedProject.projectId());

        Map<String, String> liveProjectBefore = tenants.snapshotProject(liveProject);
        Map<String, String> recentProjectBefore = tenants.snapshotProject(recentDeletedProject);

        List<String> projectTables = tablesWithColumn("project_id");
        assertThat(projectTables).isNotEmpty();
        for (String table : projectTables) {
            assertThat(owner.queryForObject("SELECT count(*) FROM " + table + " WHERE project_id = ?",
                    Long.class, expiredProject.projectId()))
                    .as("seeder must populate %s before project purge", table).isPositive();
        }

        PurgeSummary summary = purgeJob.runPurge();

        assertThat(summary.projectsPurged()).isGreaterThanOrEqualTo(1);
        assertThat(summary.failures()).isZero();
        assertThat(owner.queryForObject("SELECT count(*) FROM projects WHERE id = ?",
                Long.class, expiredProject.projectId())).isZero();
        for (String table : projectTables) {
            assertThat(owner.queryForObject("SELECT count(*) FROM " + table + " WHERE project_id = ?",
                    Long.class, expiredProject.projectId()))
                    .as("remaining rows for purged project in %s", table).isZero();
        }
        assertThat(tenants.snapshotProject(liveProject)).isEqualTo(liveProjectBefore);
        assertThat(tenants.snapshotProject(recentDeletedProject)).isEqualTo(recentProjectBefore);
        assertThat(owner.queryForObject("SELECT deleted_at IS NULL FROM workspaces WHERE id = ?",
                Boolean.class, liveWs)).isTrue();
    }

    @Test
    void deletesOldExpiredAndCancelledInvitationsWhileNeverDeletingAcceptedInvitationsOfOpenAccounts() {
        long liveWs = createWorkspace();
        User wsOwner = tenants.workspaceMember(liveWs, "OWNER");
        User invitedMember = tenants.workspaceMember(liveWs, "MEMBER");

        long oldExpired = insertInvitation(liveWs, wsOwner.id(), "old-exp@corp.test",
                Instant.now().minus(Duration.ofDays(31)), null, null, null);
        long oldRevoked = insertInvitation(liveWs, wsOwner.id(), "old-rev@corp.test",
                Instant.now().plus(Duration.ofDays(1)), null, null, Instant.now().minus(Duration.ofDays(31)));
        long recentExpired = insertInvitation(liveWs, wsOwner.id(), "recent-exp@corp.test",
                Instant.now().minus(Duration.ofDays(5)), null, null, null);
        long recentRevoked = insertInvitation(liveWs, wsOwner.id(), "recent-rev@corp.test",
                Instant.now().plus(Duration.ofDays(1)), null, null, Instant.now().minus(Duration.ofDays(5)));
        long pending = insertInvitation(liveWs, wsOwner.id(), "pending@corp.test",
                Instant.now().plus(Duration.ofDays(7)), null, null, null);
        long oldAccepted = insertInvitation(liveWs, wsOwner.id(), "accepted@corp.test",
                Instant.now().minus(Duration.ofDays(53)), Instant.now().minus(Duration.ofDays(60)),
                invitedMember.id(), null);

        PurgeSummary summary = purgeJob.runPurge();

        assertThat(summary.invitationsDeleted()).isGreaterThanOrEqualTo(2);
        assertThat(summary.failures()).isZero();
        assertThat(owner.queryForList("SELECT id FROM workspace_invitations WHERE workspace_id = ?", Long.class, liveWs))
                .containsExactlyInAnyOrder(recentExpired, recentRevoked, pending, oldAccepted)
                .doesNotContain(oldExpired, oldRevoked);

        // Role bridge proof: remove invitedMember from liveWs so the ONLY evidence that the account is
        // somebody's own is the old accepted invitation row; changing their platform role must keep
        // managed_by_workspace_id NULL.
        owner.update("DELETE FROM workspace_members WHERE workspace_id = ? AND user_id = ?", liveWs, invitedMember.id());
        ResponseEntity<JsonNode> roleChanged = exchange(HttpMethod.PUT,
                "/api/v1/platform/users/" + invitedMember.id() + "/role", adminToken(), Map.of("role", "EDITOR"));
        assertThat(roleChanged.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(owner.queryForObject("SELECT managed_by_workspace_id FROM users WHERE id = ?",
                Long.class, invitedMember.id()))
                .as("accepted invitation kept the account unmanaged by the default workspace").isNull();
    }

    @Test
    void deletesOnlyStaffAccountsExclusiveToPurgedCompanyAndKeepsIndependentOrMultiWorkspaceAccounts() {
        long expiredCompany = createWorkspace();
        long otherLiveWs = createWorkspace();
        tenants.project(expiredCompany);
        tenants.project(otherLiveWs);

        User companyOwner = tenants.workspaceMember(expiredCompany, "OWNER");
        // 1. Staff account belonging ONLY to the purged company -> deleted/anonymized.
        User exclusiveStaff = tenants.workspaceMember(expiredCompany, "MEMBER");
        owner.update("UPDATE users SET managed_by_workspace_id = ?, email = ?, activated_at = now() WHERE id = ?",
                expiredCompany, "staff-only-" + UUID.randomUUID().toString().substring(0, 8) + "@corp.test",
                exclusiveStaff.id());

        // 2. Independent (unmanaged) member of the purged company -> stays open.
        User independentMember = tenants.workspaceMember(expiredCompany, "MEMBER");
        String independentEmail = "indep-" + UUID.randomUUID().toString().substring(0, 8) + "@corp.test";
        owner.update("UPDATE users SET email = ?, activated_at = now() WHERE id = ?",
                independentEmail, independentMember.id());

        // 3. Staff account that ALSO belongs to another live workspace -> stays open, becomes unmanaged.
        User multiWorkspaceStaff = tenants.workspaceMember(expiredCompany, "MEMBER");
        tenants.joinWorkspace(multiWorkspaceStaff, otherLiveWs, "MEMBER");
        owner.update("UPDATE users SET managed_by_workspace_id = ?, activated_at = now() WHERE id = ?",
                expiredCompany, multiWorkspaceStaff.id());

        markWorkspaceDeleted(expiredCompany, Instant.now().minus(Duration.ofDays(31)),
                Instant.now().minus(Duration.ofDays(1)));

        PurgeSummary summary = purgeJob.runPurge();

        assertThat(summary.workspacesPurged()).isGreaterThanOrEqualTo(1);
        assertThat(summary.staffAccountsDeleted()).isGreaterThanOrEqualTo(1);
        assertThat(summary.failures()).isZero();
        assertThat(owner.queryForObject("SELECT count(*) FROM workspaces WHERE id = ?",
                Long.class, expiredCompany)).isZero();

        // Exclusive staff account was anonymized via AccountDeletionService.
        Map<String, Object> staffRow = owner.queryForMap(
                "SELECT username, email, password, managed_by_workspace_id, deleted_at IS NOT NULL AS deleted "
                        + "FROM users WHERE id = ?", exclusiveStaff.id());
        assertThat(staffRow)
                .containsEntry("username", "deleted-" + exclusiveStaff.id())
                .containsEntry("email", null)
                .containsEntry("password", null)
                .containsEntry("managed_by_workspace_id", null)
                .containsEntry("deleted", true);

        // Owner and independent member stay live.
        assertThat(owner.queryForObject("SELECT deleted_at IS NULL FROM users WHERE id = ?",
                Boolean.class, companyOwner.id())).isTrue();
        assertThat(owner.queryForMap("SELECT username, email, deleted_at IS NULL AS live FROM users WHERE id = ?",
                independentMember.id()))
                .containsEntry("username", independentMember.username())
                .containsEntry("email", independentEmail)
                .containsEntry("live", true);

        // Multi-workspace staff stays live and independent, keeping its other workspace membership.
        assertThat(owner.queryForMap(
                "SELECT deleted_at IS NULL AS live, managed_by_workspace_id FROM users WHERE id = ?",
                multiWorkspaceStaff.id()))
                .containsEntry("live", true)
                .containsEntry("managed_by_workspace_id", null);
        assertThat(owner.queryForList("SELECT workspace_id FROM workspace_members WHERE user_id = ?",
                Long.class, multiWorkspaceStaff.id())).containsExactly(otherLiveWs);
    }

    private long createWorkspace() {
        long id = tenants.workspace();
        cleanupWorkspaces.add(id);
        return id;
    }

    private void markWorkspaceDeleted(long workspaceId, Instant deletedAt, Instant purgeAfter) {
        owner.update("UPDATE workspaces SET deleted_at = ?, purge_after = ? WHERE id = ?",
                Timestamp.from(deletedAt), Timestamp.from(purgeAfter), workspaceId);
    }

    private long insertInvitation(long workspaceId, long invitedBy, String email,
                                  Instant expiresAt, Instant acceptedAt, Long acceptedBy, Instant revokedAt) {
        String token = AuthTokenService.newRawToken();
        return owner.queryForObject("""
                INSERT INTO workspace_invitations
                       (workspace_id, email, role, token_hash, invited_by, expires_at, accepted_at, accepted_by, revoked_at)
                VALUES (?, ?, 'MEMBER', ?, ?, ?, ?, ?, ?)
                RETURNING id
                """, Long.class, workspaceId, email, AuthTokenService.hash(token), invitedBy,
                Timestamp.from(expiresAt),
                acceptedAt == null ? null : Timestamp.from(acceptedAt),
                acceptedBy,
                revokedAt == null ? null : Timestamp.from(revokedAt));
    }

    /**
     * Dynamically lists every non-partition base/partitioned table in {@code public} carrying the given
     * column, so any new table added in future migrations is automatically asserted empty after purge.
     */
    private List<String> tablesWithColumn(String columnName) {
        return owner.queryForList("""
                SELECT c.table_name
                  FROM information_schema.columns c
                  JOIN pg_class pc ON pc.relname = c.table_name
                   AND pc.relnamespace = 'public'::regnamespace
                 WHERE c.table_schema = 'public'
                   AND c.column_name = ?
                   AND pc.relkind IN ('r', 'p')
                   AND NOT pc.relispartition
                 ORDER BY c.table_name
                """, String.class, columnName);
    }

    private void awaitWaitingLock() throws InterruptedException {
        Instant deadline = Instant.now().plusSeconds(10);
        while (owner.queryForObject("SELECT count(*) FROM pg_stat_activity "
                + "WHERE wait_event_type = 'Lock' AND datname = current_database()", Long.class) < 1) {
            assertThat(Instant.now()).as("purge job never waited on workspace row lock").isBefore(deadline);
            Thread.sleep(20);
        }
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("race barrier timed out");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
    }
}
