package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.faultlens.api.alarm.AlarmRuleLoader;
import com.faultlens.api.dto.ApiKeyDtos.CreateApiKeyRequest;
import com.faultlens.api.it.TenantFixture.Invited;
import com.faultlens.api.it.TenantFixture.ProjectData;
import com.faultlens.api.it.TenantFixture.User;
import com.faultlens.api.notification.ProjectAudienceLoader;
import com.faultlens.api.quota.QuotaService;
import com.faultlens.api.security.Actor;
import com.faultlens.api.security.JwtService;
import com.faultlens.api.service.ApiKeyService;
import com.faultlens.api.workspace.DefaultWorkspaceMembership;
import com.faultlens.collector.repository.LogSourceRepository;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.common.tenant.TenantScope;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

/**
 * Soft-deleting and restoring workspaces (P11 / 23): access revocation across every authorization
 * path (always 404, never 403), ingest key parity with unknown keys, source disabling, invitation
 * cancellation, alarm/notification stop, grace-period restore, and sole-owner account deletion.
 */
class WorkspaceDeletionIT extends AbstractIntegrationTest {
    @Autowired
    private JwtService jwt;
    @Autowired
    private ApiKeyService apiKeys;
    @Autowired
    private LogSourceRepository sources;
    @Autowired
    private AlarmRuleLoader alarmRules;
    @Autowired
    private ProjectAudienceLoader audienceLoader;
    @Autowired
    private QuotaService quotaService;

    private final JdbcTemplate owner = ownerJdbc();
    private final List<Long> extraWorkspaces = new ArrayList<>();
    private TenantFixture tenants;
    private long workspace;
    private String workspaceName;
    private TenantScope project;
    private ProjectData data;
    private User wsOwner;
    private User wsAdmin;
    private User editor;
    private User outsider;

    @BeforeEach
    void setUp() {
        tenants = new TenantFixture(owner, jwt);
        workspace = tenants.workspace();
        workspaceName = owner.queryForObject("SELECT name FROM workspaces WHERE id = ?", String.class, workspace);
        project = tenants.project(workspace);
        wsOwner = tenants.workspaceMember(workspace, "OWNER");
        wsAdmin = tenants.workspaceMember(workspace, "ADMIN");
        editor = tenants.projectMember(project, "EDITOR");
        outsider = tenants.workspaceMember(tenants.workspace(), "OWNER");
        data = tenants.seedProjectData(project, wsOwner.id(), wsOwner.username());
        tenants.seedNotificationSettings(wsOwner, "WSDEL" + UUID.randomUUID().toString().substring(0, 8));
    }

    @AfterEach
    void cleanUp() {
        List<Long> allWorkspaces = new ArrayList<>(extraWorkspaces);
        allWorkspaces.add(workspace);
        for (Long wsId : allWorkspaces) {
            for (String table : TenantFixture.PROJECT_TABLES.reversed()) {
                owner.update("DELETE FROM " + table + " WHERE workspace_id = ?", wsId);
            }
            owner.update("DELETE FROM projects WHERE workspace_id = ?", wsId);
            owner.update("DELETE FROM workspaces WHERE id = ?", wsId);
        }
        extraWorkspaces.clear();
        tenants.cleanUp();
    }

    @Test
    void ownerDeleteImmediatelyRevokesAccessStopsSourcesCancelsInvitationsAndRejectsIngestKeys() {
        String ingestKey = TenantContext.runAs(workspace, project.projectId(), () -> apiKeys.create(
                new CreateApiKeyRequest("ws-del-ingest", List.of("logs:ingest"), null, data.source()),
                new Actor(wsOwner.id(), wsOwner.username()))).token();
        String readKey = TenantContext.runAs(workspace, project.projectId(), () -> apiKeys.create(
                new CreateApiKeyRequest("ws-del-read", List.of("logs:read"), null, null),
                new Actor(wsOwner.id(), wsOwner.username()))).token();
        Invited pendingInvitation = tenants.invitation(workspace, wsOwner);

        // Sanity before delete: workspace, logs, ingest key and alarm rules all work.
        assertThat(exchangeInProject(project.projectId(), HttpMethod.GET, "/api/v1/logs", editor.token(), null)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(apiKeys.verify(ingestKey)).isPresent();
        assertThat(quotaService.dailyLineLimits()).containsKey(workspace);

        ResponseEntity<JsonNode> deleted = deleteWorkspace(wsOwner, workspace, workspaceName);
        assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        // deleted_at and purge_after (~30 days) are persisted.
        Map<String, Object> timestamps = owner.queryForMap(
                "SELECT deleted_at, purge_after FROM workspaces WHERE id = ?", workspace);
        Instant deletedAt = ((java.sql.Timestamp) timestamps.get("deleted_at")).toInstant();
        Instant purgeAfter = ((java.sql.Timestamp) timestamps.get("purge_after")).toInstant();
        assertThat(Duration.between(deletedAt, purgeAfter)).isEqualTo(Duration.ofDays(30));

        // Every member loses access immediately and receives 404 (never 403) everywhere.
        for (User member : List.of(wsOwner, wsAdmin, editor)) {
            JsonNode liveWorkspaces = exchange(HttpMethod.GET, "/api/v1/workspaces", member.token(), null)
                    .getBody().at("/data");
            assertThat(idsOf(liveWorkspaces)).doesNotContain(workspace);

            assertError(exchange(HttpMethod.PATCH, "/api/v1/workspaces/" + workspace, member.token(),
                    Map.of("name", "revived")), HttpStatus.NOT_FOUND, "WORKSPACE_NOT_FOUND", "patch workspace");
            assertError(exchange(HttpMethod.GET, "/api/v1/workspaces/" + workspace + "/members", member.token(), null),
                    HttpStatus.NOT_FOUND, "WORKSPACE_NOT_FOUND", "list members");
            assertError(exchange(HttpMethod.GET, "/api/v1/workspaces/" + workspace + "/invitations", member.token(), null),
                    HttpStatus.NOT_FOUND, "WORKSPACE_NOT_FOUND", "list invitations");
            assertError(exchange(HttpMethod.GET, "/api/v1/workspaces/" + workspace + "/usage", member.token(), null),
                    HttpStatus.NOT_FOUND, "WORKSPACE_NOT_FOUND", "usage");
            assertError(exchange(HttpMethod.PATCH, "/api/v1/projects/" + project.projectId(), member.token(),
                    Map.of("name", "x")), HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND", "patch project");
            assertError(exchangeInProject(project.projectId(), HttpMethod.GET, "/api/v1/logs", member.token(), null),
                    HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND", "logs");
            assertError(exchangeInProject(project.projectId(), HttpMethod.GET, "/api/v1/sources", member.token(), null),
                    HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND", "sources");
            assertError(exchangeInProject(project.projectId(), HttpMethod.GET, "/api/v1/alarms", member.token(), null),
                    HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND", "alarms");
        }

        // Deleting a second time also answers 404.
        assertError(deleteWorkspace(wsOwner, workspace, workspaceName),
                HttpStatus.NOT_FOUND, "WORKSPACE_NOT_FOUND", "delete twice");

        // HTTP ingest and read API keys get the exact same 401 INVALID_API_KEY response as an unknown key.
        ResponseEntity<JsonNode> unknownIngest = ingestWithKey("flk_deadbeef_00000000000000000000000000000000");
        ResponseEntity<JsonNode> deletedIngest = ingestWithKey(ingestKey);
        assertError(unknownIngest, HttpStatus.UNAUTHORIZED, "INVALID_API_KEY", "unknown key");
        assertError(deletedIngest, HttpStatus.UNAUTHORIZED, "INVALID_API_KEY", "deleted workspace ingest key");
        assertThat(deletedIngest.getBody().at("/error/message"))
                .isEqualTo(unknownIngest.getBody().at("/error/message"));
        assertError(exchange(HttpMethod.GET, "/api/v1/logs", readKey, null),
                HttpStatus.UNAUTHORIZED, "INVALID_API_KEY", "deleted workspace read key");

        // Sources are disabled and excluded from the collector's enabled source query.
        assertThat(owner.queryForObject("SELECT enabled FROM log_sources WHERE id = ?", Boolean.class, data.source()))
                .isFalse();
        assertThat(TenantContext.runAsSystem("test", () -> sources.findByEnabledTrue())
                .stream().map(s -> s.getId())).doesNotContain(data.source());

        // Pending invitations are cancelled and their tokens stop working.
        assertThat(owner.queryForObject("SELECT revoked_at IS NOT NULL FROM workspace_invitations WHERE id = ?",
                Boolean.class, pendingInvitation.id())).isTrue();
        assertError(exchange(HttpMethod.POST, "/api/v1/invitations/preview", null,
                Map.of("token", pendingInvitation.token())),
                HttpStatus.BAD_REQUEST, "INVALID_TOKEN", "cancelled invitation preview");

        // Alarm rules, notification audience and daily quota limits stop immediately.
        assertThat(TenantContext.runAs(workspace, project.projectId(),
                () -> alarmRules.loadForProject(project.projectId()))).isEmpty();
        assertThat(audienceLoader.load(project.projectId()).recipients()).isEmpty();
        assertThat(quotaService.dailyLineLimits()).doesNotContainKey(workspace);
    }

    @Test
    void nonOwnersStrangersPlatformAdminsAndProtectedWorkspacesCannotDelete() {
        User platformAdmin = tenants.platformAdmin();

        assertError(deleteWorkspace(wsAdmin, workspace, workspaceName),
                HttpStatus.FORBIDDEN, "ACCESS_DENIED", "workspace admin");
        assertError(deleteWorkspace(editor, workspace, workspaceName),
                HttpStatus.FORBIDDEN, "ACCESS_DENIED", "workspace member");
        assertError(deleteWorkspace(outsider, workspace, workspaceName),
                HttpStatus.NOT_FOUND, "WORKSPACE_NOT_FOUND", "non-member");
        assertError(deleteWorkspace(platformAdmin, workspace, workspaceName),
                HttpStatus.NOT_FOUND, "WORKSPACE_NOT_FOUND", "non-member platform admin");
        assertError(deleteWorkspace(wsOwner, workspace, null),
                HttpStatus.BAD_REQUEST, "CONFIRMATION_MISMATCH", "missing confirmation");
        assertError(deleteWorkspace(wsOwner, workspace, "wrong-name"),
                HttpStatus.BAD_REQUEST, "CONFIRMATION_MISMATCH", "wrong confirmation");

        // Default workspace (id 1) cannot be deleted even by its owner.
        String defaultName = owner.queryForObject("SELECT name FROM workspaces WHERE id = ?", String.class,
                DefaultWorkspaceMembership.DEFAULT_WORKSPACE_ID);
        assertError(exchange(HttpMethod.DELETE,
                        "/api/v1/workspaces/" + DefaultWorkspaceMembership.DEFAULT_WORKSPACE_ID
                                + "?confirm_name=" + encode(defaultName), adminToken(), null),
                HttpStatus.CONFLICT, "DEFAULT_WORKSPACE_PROTECTED", "default workspace");

        // Personal workspace cannot be deleted via DELETE /workspaces/{id} (removed with account deletion).
        String personalSlug = "wsdel-p-" + UUID.randomUUID().toString().substring(0, 8);
        long personalId = owner.queryForObject(
                "INSERT INTO workspaces (slug, name, type) VALUES (?, ?, 'PERSONAL') RETURNING id",
                Long.class, personalSlug, personalSlug);
        extraWorkspaces.add(personalId);
        tenants.joinWorkspace(wsOwner, personalId, "OWNER");
        assertError(deleteWorkspace(wsOwner, personalId, personalSlug),
                HttpStatus.CONFLICT, "PERSONAL_WORKSPACE_PROTECTED", "personal workspace");

        assertThat(owner.queryForObject("SELECT deleted_at IS NULL FROM workspaces WHERE id = ?",
                Boolean.class, workspace)).isTrue();
        assertThat(owner.queryForObject("SELECT deleted_at IS NULL FROM workspaces WHERE id = ?",
                Boolean.class, personalId)).isTrue();
    }

    @Test
    void ownerListsDeletedWorkspacesAndRestoresWithinWindowWithSourcesStillDisabled() {
        Invited pendingInvitation = tenants.invitation(workspace, wsOwner);
        assertThat(deleteWorkspace(wsOwner, workspace, workspaceName).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);

        // Only the owner sees the deleted workspace in GET /api/v1/workspaces/deleted.
        ResponseEntity<JsonNode> ownerDeleted = exchange(HttpMethod.GET, "/api/v1/workspaces/deleted",
                wsOwner.token(), null);
        assertThat(ownerDeleted.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(idsOf(ownerDeleted.getBody().at("/data"))).containsExactly(workspace);
        JsonNode entry = ownerDeleted.getBody().at("/data/0");
        assertThat(entry.at("/name").asText()).isEqualTo(workspaceName);
        assertThat(entry.at("/type").asText()).isEqualTo("COMPANY");
        assertThat(entry.at("/deleted_at").asText()).isNotBlank();
        assertThat(entry.at("/purge_after").asText()).isNotBlank();

        for (User nonOwner : List.of(wsAdmin, editor, outsider, tenants.platformAdmin())) {
            assertThat(idsOf(exchange(HttpMethod.GET, "/api/v1/workspaces/deleted", nonOwner.token(), null)
                    .getBody().at("/data"))).doesNotContain(workspace);
            assertError(exchange(HttpMethod.POST, "/api/v1/workspaces/" + workspace + "/restore",
                    nonOwner.token(), null), HttpStatus.NOT_FOUND, "WORKSPACE_NOT_FOUND",
                    "restore by non-owner " + nonOwner.username());
        }

        // Owner restores within the window.
        ResponseEntity<JsonNode> restored = exchange(HttpMethod.POST, "/api/v1/workspaces/" + workspace + "/restore",
                wsOwner.token(), null);
        assertThat(restored.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(restored.getBody().at("/data/id").asLong()).isEqualTo(workspace);
        assertThat(restored.getBody().at("/data/role").asText()).isEqualTo("OWNER");
        assertThat(idsOf(restored.getBody().at("/data/projects"))).contains(project.projectId());

        // No longer listed as deleted; data and member access are back.
        assertThat(idsOf(exchange(HttpMethod.GET, "/api/v1/workspaces/deleted", wsOwner.token(), null)
                .getBody().at("/data"))).doesNotContain(workspace);
        assertThat(exchangeInProject(project.projectId(), HttpMethod.GET, "/api/v1/logs", editor.token(), null)
                .getStatusCode()).isEqualTo(HttpStatus.OK);

        // Sources STAY disabled after restore until the owner re-enables them.
        assertThat(owner.queryForObject("SELECT enabled FROM log_sources WHERE id = ?", Boolean.class, data.source()))
                .isFalse();
        assertThat(exchangeInProject(project.projectId(), HttpMethod.POST,
                "/api/v1/sources/" + data.source() + "/enable", wsOwner.token(), null).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(owner.queryForObject("SELECT enabled FROM log_sources WHERE id = ?", Boolean.class, data.source()))
                .isTrue();

        // Previously cancelled invitations remain cancelled.
        assertThat(owner.queryForObject("SELECT revoked_at IS NOT NULL FROM workspace_invitations WHERE id = ?",
                Boolean.class, pendingInvitation.id())).isTrue();

        // Calling restore on a live workspace returns 404.
        assertError(exchange(HttpMethod.POST, "/api/v1/workspaces/" + workspace + "/restore",
                wsOwner.token(), null), HttpStatus.NOT_FOUND, "WORKSPACE_NOT_FOUND", "restore live workspace");
    }

    @Test
    void restoreAfterPurgeWindowReturns404AndDeletedListOmitsIt() {
        assertThat(deleteWorkspace(wsOwner, workspace, workspaceName).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        owner.update("UPDATE workspaces SET deleted_at = now() - interval '31 days', "
                + "purge_after = now() - interval '1 minute' WHERE id = ?", workspace);

        assertThat(idsOf(exchange(HttpMethod.GET, "/api/v1/workspaces/deleted", wsOwner.token(), null)
                .getBody().at("/data"))).doesNotContain(workspace);
        assertError(exchange(HttpMethod.POST, "/api/v1/workspaces/" + workspace + "/restore",
                wsOwner.token(), null), HttpStatus.NOT_FOUND, "WORKSPACE_NOT_FOUND", "restore after window");
        assertThat(owner.queryForObject("SELECT deleted_at IS NOT NULL FROM workspaces WHERE id = ?",
                Boolean.class, workspace)).isTrue();
    }

    @Test
    void softDeletedWorkspaceDoesNotBlockSoleOwnerAccountDeletion() {
        // While live with other members, the sole owner cannot be deleted (409 SOLE_OWNER).
        assertError(exchange(HttpMethod.DELETE, "/api/v1/platform/users/" + wsOwner.id(), adminToken(), null),
                HttpStatus.CONFLICT, "SOLE_OWNER", "live workspace blocks account deletion");

        // After soft-deleting the workspace, deleting the owner account succeeds; the workspace stays
        // soft-deleted for WorkspacePurgeJob.
        assertThat(deleteWorkspace(wsOwner, workspace, workspaceName).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(exchange(HttpMethod.DELETE, "/api/v1/platform/users/" + wsOwner.id(), adminToken(), null)
                .getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        assertThat(owner.queryForObject("SELECT deleted_at IS NOT NULL FROM users WHERE id = ?",
                Boolean.class, wsOwner.id())).isTrue();
        assertThat(owner.queryForObject("SELECT deleted_at IS NOT NULL AND purge_after IS NOT NULL FROM workspaces "
                + "WHERE id = ?", Boolean.class, workspace)).isTrue();
    }

    @Test
    void strangerRestoreDoesNotLockLiveWorkspaceOfAnotherTenant() throws Exception {
        try (Connection holder = owner.getDataSource().getConnection(); Statement sql = holder.createStatement()) {
            holder.setAutoCommit(false);
            sql.execute("SELECT 1 FROM workspaces WHERE id = " + workspace + " FOR UPDATE");

            // While the live workspace row is exclusively locked, non-matching callers must get 404
            // immediately without attempting to lock the row.
            assertError(exchange(HttpMethod.POST, "/api/v1/workspaces/" + workspace + "/restore",
                    outsider.token(), null), HttpStatus.NOT_FOUND, "WORKSPACE_NOT_FOUND", "stranger on locked live workspace");
            assertError(exchange(HttpMethod.POST, "/api/v1/workspaces/" + workspace + "/restore",
                    wsOwner.token(), null), HttpStatus.NOT_FOUND, "WORKSPACE_NOT_FOUND", "owner on locked live workspace");

            holder.rollback();
        }
    }

    @Test
    void restoreReturns409WhenWorkspaceRowLockTimesOut() throws Exception {
        assertThat(deleteWorkspace(wsOwner, workspace, workspaceName).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);

        try (Connection holder = owner.getDataSource().getConnection(); Statement sql = holder.createStatement()) {
            holder.setAutoCommit(false);
            sql.execute("SELECT 1 FROM workspaces WHERE id = " + workspace + " FOR UPDATE");

            // A stranger still receives 404 immediately without waiting on the locked deleted workspace.
            assertError(exchange(HttpMethod.POST, "/api/v1/workspaces/" + workspace + "/restore",
                    outsider.token(), null), HttpStatus.NOT_FOUND, "WORKSPACE_NOT_FOUND",
                    "stranger on locked deleted workspace");

            ResponseEntity<JsonNode> timedOut = CompletableFuture.supplyAsync(() -> exchange(
                            HttpMethod.POST, "/api/v1/workspaces/" + workspace + "/restore", wsOwner.token(), null))
                    .get(20, TimeUnit.SECONDS);
            assertError(timedOut, HttpStatus.CONFLICT, "CONCURRENT_CHANGE", "lock timeout on restore");

            holder.rollback();
        }

        // Workspace stays soft-deleted and restores cleanly once the lock is released.
        assertThat(owner.queryForObject("SELECT deleted_at IS NOT NULL FROM workspaces WHERE id = ?",
                Boolean.class, workspace)).isTrue();
        assertThat(exchange(HttpMethod.POST, "/api/v1/workspaces/" + workspace + "/restore", wsOwner.token(), null)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void platformRoleChangeDuringSoftDeleteRestoreWindowDoesNotMakeCompanyOwnerManaged() {
        assertThat(owner.queryForObject("SELECT managed_by_workspace_id FROM users WHERE id = ?",
                Long.class, wsOwner.id())).isNull();
        assertThat(deleteWorkspace(wsOwner, workspace, workspaceName).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);

        // Changing the owner's platform role while their only company is soft-deleted must NOT hand
        // the account to the default workspace.
        assertThat(exchange(HttpMethod.PUT, "/api/v1/platform/users/" + wsOwner.id() + "/role", adminToken(),
                Map.of("role", "EDITOR")).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(owner.queryForObject("SELECT managed_by_workspace_id FROM users WHERE id = ?",
                Long.class, wsOwner.id())).isNull();

        User defaultAdmin = tenants.workspaceMember(DefaultWorkspaceMembership.DEFAULT_WORKSPACE_ID, "ADMIN");
        assertError(exchange(HttpMethod.POST,
                        "/api/v1/workspaces/" + DefaultWorkspaceMembership.DEFAULT_WORKSPACE_ID
                                + "/members/" + wsOwner.id() + "/reset-password",
                        defaultAdmin.token(), Map.of("temporary_password", "Hijack-Pass-1!")),
                HttpStatus.FORBIDDEN, "NOT_MANAGED", "default workspace admin cannot reset soft-deleted company owner");

        // Owner still restores their company intact.
        assertThat(exchange(HttpMethod.POST, "/api/v1/workspaces/" + workspace + "/restore", wsOwner.token(), null)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    private ResponseEntity<JsonNode> deleteWorkspace(User actor, long workspaceId, String confirmName) {
        String query = confirmName == null ? "" : "?confirm_name=" + encode(confirmName);
        return exchange(HttpMethod.DELETE, "/api/v1/workspaces/" + workspaceId + query, actor.token(), null);
    }

    private ResponseEntity<JsonNode> ingestWithKey(String apiKey) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-FaultLens-Key", apiKey);
        return rest.exchange("/api/v1/ingest/logs", HttpMethod.POST,
                new HttpEntity<>(List.of(Map.of("message", "probe", "severity", "INFO")), headers),
                JsonNode.class);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static List<Long> idsOf(JsonNode array) {
        List<Long> ids = new ArrayList<>();
        array.forEach(node -> ids.add(node.at("/id").asLong()));
        return ids;
    }

    private static void assertError(ResponseEntity<JsonNode> response, HttpStatusCode status,
                                    String code, String context) {
        assertThat(response.getStatusCode().value()).as(context).isEqualTo(status.value());
        assertThat(response.getBody().at("/error/code").asText()).as(context).isEqualTo(code);
    }
}
