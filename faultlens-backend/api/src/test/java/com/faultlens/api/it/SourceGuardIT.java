package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.faultlens.api.it.TenantFixture.User;
import com.faultlens.api.security.JwtService;
import com.faultlens.collector.adapter.SshTargetPolicy;
import com.faultlens.collector.service.CollectorOrchestrator;
import com.faultlens.common.tenant.HostSourcePermissions;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.common.tenant.TenantScope;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * P11 / 21: without {@code workspaces.allow_host_sources} nobody reads the server's own files,
 * containers or cluster, or reaches its internal network, through a log source: not on any endpoint,
 * and not with a row that is already there.
 */
class SourceGuardIT extends AbstractIntegrationTest {
    private static final String FP = "SHA256:47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU";
    private static final String TYPE_NOT_ALLOWED = "SOURCE_TYPE_NOT_ALLOWED";
    private static final String SOURCES = "/api/v1/sources";
    private static final ObjectMapper JSON = new ObjectMapper();

    private final JdbcTemplate owner = ownerJdbc();
    @Autowired
    private JwtService jwt;
    @Autowired
    private CollectorOrchestrator orchestrator;
    @Autowired
    private HostSourcePermissions permissions;

    private TenantFixture tenants;
    private TenantScope project;
    private User admin;

    @BeforeEach
    void setUp() {
        tenants = new TenantFixture(owner, jwt);
        project = tenants.project(tenants.workspace());
        admin = tenants.workspaceMember(project.workspaceId(), "OWNER");
    }

    @AfterEach
    void tearDown() {
        owner.update("DELETE FROM log_sources WHERE project_id = ?", project.projectId());
        orchestrator.reconcile(); // stops what a test left running
        tenants.cleanUp();
    }

    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.1", "10.0.0.5", "169.254.169.254", "::1", "localhost"})
    void internalSshTargetsAreRefusedOnEveryPath(String host) throws Exception {
        Map<String, Object> internal = body("SSH", ssh(host));
        long publicSource = insertSource("SSH", ssh("93.184.216.34"), false);
        long oldInternalSource = insertSource("SSH", ssh(host), false);

        assertRefused(send(HttpMethod.POST, SOURCES, internal), "create");
        assertRefused(send(HttpMethod.PUT, SOURCES + "/" + publicSource, internal), "update");
        assertRefused(send(HttpMethod.POST, SOURCES + "/test-config", internal), "test-config");
        assertRefused(send(HttpMethod.POST, SOURCES + "/" + publicSource + "/test", internal), "test with a new config");
        assertRefused(send(HttpMethod.POST, SOURCES + "/" + oldInternalSource + "/test", null), "test as stored");
        assertRefused(send(HttpMethod.POST, SOURCES + "/" + oldInternalSource + "/enable", null), "enable");

        assertThat(owner.queryForObject("SELECT count(*) FROM log_sources WHERE project_id = ?", Long.class,
                project.projectId())).as("nothing was created").isEqualTo(2);
        assertThat(config(publicSource)).contains("93.184.216.34");
        assertThat(enabled(oldInternalSource)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"DOCKER", "LOCAL_FILE", "KUBERNETES"})
    void hostSourceTypesAreRefusedOnEveryPath(String type) throws Exception {
        // Outside the allowed directories: the answer must be about the type, not about the path.
        Map<String, Object> body = body(type, Map.of("logFilePath", "/etc/passwd"));
        long httpSource = insertSource("HTTP", Map.of(), false);
        long oldSource = insertSource(type, Map.of("logFilePath", "/etc/passwd"), false);

        assertTypeRefused(send(HttpMethod.POST, SOURCES, body), "create");
        assertTypeRefused(send(HttpMethod.PUT, SOURCES + "/" + oldSource, body), "update");
        assertTypeRefused(send(HttpMethod.PUT, SOURCES + "/" + httpSource, body), "update to the type");
        assertTypeRefused(send(HttpMethod.POST, SOURCES + "/" + oldSource + "/enable", null), "enable");
        assertTypeRefused(send(HttpMethod.POST, SOURCES + "/test-config", body), "test-config");
        assertTypeRefused(send(HttpMethod.POST, SOURCES + "/" + oldSource + "/test", null), "test as stored");
        assertTypeRefused(send(HttpMethod.POST, SOURCES + "/" + oldSource + "/test", body), "test with a new config");
        assertTypeRefused(send(HttpMethod.POST, SOURCES + "/" + httpSource + "/test", body), "test as another type");

        assertThat(owner.queryForObject("SELECT count(*) FROM log_sources WHERE project_id = ?", Long.class,
                project.projectId())).as("nothing was created").isEqualTo(2);
        assertThat(enabled(oldSource)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"DOCKER", "LOCAL_FILE", "KUBERNETES"})
    void anExistingHostSourceCanStillBeListedDisabledAndDeleted(String type) throws Exception {
        long source = insertSource(type, Map.of(), true);

        ResponseEntity<JsonNode> list = send(HttpMethod.GET, SOURCES, null);
        assertThat(list.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(list.getBody().at("/data").valueStream().map(item -> item.at("/id").asLong())).containsExactly(source);

        assertThat(send(HttpMethod.POST, SOURCES + "/" + source + "/disable", null).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(enabled(source)).isFalse();

        assertThat(send(HttpMethod.DELETE, SOURCES + "/" + source, null).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(owner.queryForList("SELECT id FROM log_sources WHERE id = ?", source)).isEmpty();
    }

    @Test
    void aWorkspaceWithThePermissionMayCreateTestAndEnableALocalFileSource() throws Exception {
        tenants.allowHostSources(project.workspaceId(), true);
        Map<String, Object> body = body("LOCAL_FILE", Map.of("logFilePath", logFile().toString()));

        assertThat(send(HttpMethod.POST, SOURCES + "/test-config", body).getBody().at("/data/connected").asBoolean())
                .isTrue();
        ResponseEntity<JsonNode> created = send(HttpMethod.POST, SOURCES, body);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long source = created.getBody().at("/data/id").asLong();
        assertThat(send(HttpMethod.POST, SOURCES + "/" + source + "/enable", null).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(orchestrator.isStreaming(source)).isTrue();
    }

    /** The API never sees this one: it was there before the rule, or before the permission was taken away. */
    @Test
    void theCollectorFollowsThePermissionOfAnExistingSource() throws Exception {
        long source = insertSource("LOCAL_FILE", Map.of("logFilePath", logFile().toString()), true);

        orchestrator.reconcile();
        assertThat(orchestrator.isStreaming(source)).as("without permission").isFalse();
        assertThat(health(source)).containsEntry("status", "ERROR");
        assertThat((String) health(source).get("last_error")).startsWith(TYPE_NOT_ALLOWED + ":");
        Object reportedAt = health(source).get("last_error_at");
        orchestrator.reconcile();
        assertThat(health(source).get("last_error_at")).as("reported once").isEqualTo(reportedAt);

        tenants.allowHostSources(project.workspaceId(), true);
        orchestrator.reconcile();
        assertThat(orchestrator.isStreaming(source)).as("starts by itself").isTrue();
        assertThat(health(source)).containsEntry("status", "CONNECTED");

        tenants.allowHostSources(project.workspaceId(), false);
        orchestrator.reconcile();
        assertThat(orchestrator.isStreaming(source)).as("permission taken away").isFalse();
        await().atMost(Duration.ofSeconds(10)).untilAsserted(
                () -> assertThat(health(source)).containsEntry("status", "ERROR"));
        assertThat(orchestrator.isCollectedAnywhere(source)).as("its lease is free").isFalse();
    }

    /** The application's own role reads it in a request and, without a scope, in the collector. */
    @Test
    void thePermissionIsReadTheSameWayInEveryScopeAndNeverForADeletedWorkspace() {
        long permitted = tenants.workspace();
        tenants.allowHostSources(permitted, true);
        long refused = project.workspaceId();

        assertThat(permissions.allowed(permitted)).as("no scope").isTrue();
        assertThat(permissions.allowed(refused)).isFalse();
        assertThat(permissions.allowed(null)).isFalse();
        TenantContext.runAs(refused, project.projectId(), () -> {
            assertThat(permissions.allowed(permitted)).isTrue();
            assertThat(permissions.allowed(refused)).isFalse();
        });
        assertThat(permissions.permittedWorkspaceIds()).contains(permitted, DEFAULT_PROJECT).doesNotContain(refused);

        owner.update("UPDATE workspaces SET deleted_at = now() WHERE id = ?", permitted);
        assertThat(permissions.allowed(permitted)).as("deleted").isFalse();
        assertThat(permissions.permittedWorkspaceIds()).doesNotContain(permitted);
    }

    @Test
    void theWorkspaceListSaysWhetherHostSourcesAreAllowed() {
        assertThat(allowHostSourcesInList()).isEqualTo("false");

        tenants.allowHostSources(project.workspaceId(), true);

        assertThat(allowHostSourcesInList()).isEqualTo("true");
    }

    private String allowHostSourcesInList() {
        return exchange(HttpMethod.GET, "/api/v1/workspaces", admin.token(), null)
                .getBody().at("/data/0/allow_host_sources").toString();
    }

    private ResponseEntity<JsonNode> send(HttpMethod method, String path, Object body) {
        return exchangeInProject(project.projectId(), method, path, admin.token(), body);
    }

    private static void assertRefused(ResponseEntity<JsonNode> response, String context) {
        assertThat(response.getStatusCode()).as(context).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody().at("/error/code").asText()).as(context)
                .isEqualTo(SshTargetPolicy.CODE_TARGET_NOT_ALLOWED);
    }

    private static void assertTypeRefused(ResponseEntity<JsonNode> response, String context) {
        assertThat(response.getStatusCode()).as(context).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(response.getBody().at("/error/code").asText()).as(context).isEqualTo(TYPE_NOT_ALLOWED);
    }

    private static Map<String, Object> body(String type, Map<String, String> config) throws Exception {
        return Map.of("name", "guard-it", "type", type, "config", JSON.writeValueAsString(config), "enabled", false);
    }

    private static Map<String, String> ssh(String host) {
        return Map.of("host", host, "port", "22", "username", "deploy", "password", "pw",
                "hostKeyFingerprint", FP, "mode", "file", "logFilePath", "/var/log/app.log");
    }

    /** A row as an older version left it: no rule of the API was asked. */
    private long insertSource(String type, Map<String, String> config, boolean enabled) throws Exception {
        return owner.queryForObject("INSERT INTO log_sources (workspace_id, project_id, name, type, config, enabled) "
                        + "VALUES (?, ?, ?, ?, ?::jsonb, ?) RETURNING id", Long.class, project.workspaceId(),
                project.projectId(), "guard-" + UUID.randomUUID(), type, JSON.writeValueAsString(config), enabled);
    }

    private static Path logFile() throws Exception {
        Path file = Files.createTempFile("faultlens-source-guard-", ".log");
        file.toFile().deleteOnExit();
        return file;
    }

    private Map<String, Object> health(long source) {
        return owner.queryForMap("SELECT status, last_error, last_error_at FROM log_sources WHERE id = ?", source);
    }

    private boolean enabled(long source) {
        return owner.queryForObject("SELECT enabled FROM log_sources WHERE id = ?", Boolean.class, source);
    }

    private String config(long source) {
        return owner.queryForObject("SELECT config::text FROM log_sources WHERE id = ?", String.class, source);
    }
}
