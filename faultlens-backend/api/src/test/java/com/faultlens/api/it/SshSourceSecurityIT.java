package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.faultlens.api.it.TenantFixture.User;
import com.faultlens.api.security.JwtService;
import com.faultlens.collector.adapter.SshTargetPolicy;
import com.faultlens.collector.mapper.SourceConfigSecrets;
import com.faultlens.collector.service.LogSourceService;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.common.tenant.TenantScope;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * End-to-end API security tests for SSH log sources:
 * <ul>
 *   <li>prevents stored secret exfiltration via retargeting on {@code PUT /sources/{id}} and
 *       {@code POST /sources/{id}/test},</li>
 *   <li>enforces {@code override.type == existing.type} on {@code POST /sources/{id}/test},</li>
 *   <li>blocks private/internal SSH targets by default ({@code SSH_TARGET_NOT_ALLOWED}),</li>
 *   <li>rate-limits connection test endpoints per user and project (429 + {@code Retry-After}).</li>
 * </ul>
 */
class SshSourceSecurityIT extends AbstractIntegrationTest {
    private static final String FP_A = "SHA256:47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU";
    private static final String FP_B = "SHA256:9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0";
    private static final String MASK = SourceConfigSecrets.MASK;
    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired
    private JwtService jwt;
    @Autowired
    private LogSourceService logSourceService;

    private TenantFixture tenants;
    private TenantScope project;
    private User editor;

    @BeforeEach
    void setUp() {
        tenants = new TenantFixture(ownerJdbc(), jwt);
        long workspace = tenants.workspace();
        project = tenants.project(workspace);
        editor = tenants.projectMember(project, "EDITOR");
    }

    @AfterEach
    void tearDown() {
        tenants.cleanUp();
    }

    @Test
    void editorCannotExfiltrateStoredPasswordByRetargetingUpdateOrTestOverride() throws Exception {
        // Otherwise the attempts with type DOCKER end at the type (SourceGuardIT) and not at the secret.
        tenants.allowHostSources(project.workspaceId(), true);
        String initialConfig = JSON.writeValueAsString(Map.of(
                "host", "93.184.216.34",
                "port", "22",
                "username", "deploy",
                "password", "super-secret-password",
                "hostKeyFingerprint", FP_A,
                "mode", "file",
                "logFilePath", "/var/log/app.log"));

        ResponseEntity<JsonNode> created = exchangeInProject(
                project.projectId(), HttpMethod.POST, "/api/v1/sources", editor.token(),
                Map.of("name", "prod-ssh", "type", "SSH", "config", initialConfig, "enabled", false));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long sourceId = created.getBody().at("/data/id").asLong();
        assertThat(created.getBody().at("/data/config").asText()).doesNotContain("super-secret-password");

        // Retarget attempts with masked password: host, port, username, hostKeyFingerprint, type
        List<Map<String, Object>> retargetAttempts = List.of(
                sourceBody("SSH", Map.of(
                        "host", "198.51.100.10", "port", "22", "username", "deploy",
                        "password", MASK, "hostKeyFingerprint", FP_A,
                        "mode", "file", "logFilePath", "/var/log/app.log")),
                sourceBody("SSH", Map.of(
                        "host", "93.184.216.34", "port", "2222", "username", "deploy",
                        "password", MASK, "hostKeyFingerprint", FP_A,
                        "mode", "file", "logFilePath", "/var/log/app.log")),
                sourceBody("SSH", Map.of(
                        "host", "93.184.216.34", "port", "22", "username", "attacker",
                        "password", MASK, "hostKeyFingerprint", FP_A,
                        "mode", "file", "logFilePath", "/var/log/app.log")),
                sourceBody("SSH", Map.of(
                        "host", "93.184.216.34", "port", "22", "username", "deploy",
                        "password", MASK, "hostKeyFingerprint", FP_B,
                        "mode", "file", "logFilePath", "/var/log/app.log")),
                sourceBody("DOCKER", Map.of(
                        "host", "93.184.216.34", "port", "22", "username", "deploy",
                        "password", MASK))
        );

        for (Map<String, Object> attempt : retargetAttempts) {
            ResponseEntity<JsonNode> updateResp = exchangeInProject(
                    project.projectId(), HttpMethod.PUT, "/api/v1/sources/" + sourceId, editor.token(), attempt);
            assertThat(updateResp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(updateResp.getBody().at("/error/code").asText())
                    .isEqualTo(SourceConfigSecrets.CODE_CREDENTIALS_REQUIRED);

            ResponseEntity<JsonNode> testResp = exchangeInProject(
                    project.projectId(), HttpMethod.POST, "/api/v1/sources/" + sourceId + "/test",
                    editor.token(), attempt);
            assertThat(testResp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(testResp.getBody().at("/error/code").asText())
                    .isEqualTo(SourceConfigSecrets.CODE_CREDENTIALS_REQUIRED);
        }

        // Changing override.type on POST /sources/{id}/test even without mask must be rejected (400)
        ResponseEntity<JsonNode> typeMismatch = exchangeInProject(
                project.projectId(), HttpMethod.POST, "/api/v1/sources/" + sourceId + "/test",
                editor.token(),
                sourceBody("DOCKER", Map.of("dockerHost", "tcp://docker-proxy:2375", "containerId", "app")));
        assertThat(typeMismatch.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(typeMismatch.getBody().at("/error/code").asText())
                .isEqualTo(LogSourceService.CODE_SOURCE_TYPE_MISMATCH);

        // Editing logFilePath with unchanged host/port/username/fingerprint/type preserves stored secret
        ResponseEntity<JsonNode> validUpdate = exchangeInProject(
                project.projectId(), HttpMethod.PUT, "/api/v1/sources/" + sourceId, editor.token(),
                sourceBody("SSH", Map.of(
                        "host", "93.184.216.34", "port", "22", "username", "deploy",
                        "password", MASK, "hostKeyFingerprint", FP_A,
                        "mode", "file", "logFilePath", "/var/log/updated.log")));
        assertThat(validUpdate.getStatusCode()).isEqualTo(HttpStatus.OK);

        String storedConfig = ownerJdbc().queryForObject(
                "select config::text from log_sources where id = ?", String.class, sourceId);
        assertThat(storedConfig)
                .doesNotContain("super-secret-password")
                .contains("enc:v1:")
                .contains("/var/log/updated.log");

        String decryptedConfig = TenantContext.runAs(project.workspaceId(), project.projectId(),
                () -> logSourceService.get(sourceId).getConfig());
        assertThat(decryptedConfig)
                .contains("super-secret-password")
                .contains("/var/log/updated.log");
    }

    @Test
    void rejectsPrivateAndMetadataSshTargetsAcrossCreateUpdateAndTestPaths() throws Exception {
        for (String privateHost : List.of("127.0.0.1", "169.254.169.254", "10.0.0.5", "::1", "localhost")) {
            Map<String, Object> body = sourceBody("SSH", Map.of(
                    "host", privateHost,
                    "port", "22",
                    "username", "deploy",
                    "password", "pw",
                    "hostKeyFingerprint", FP_A,
                    "mode", "file",
                    "logFilePath", "/var/log/app.log"));

            ResponseEntity<JsonNode> createResp = exchangeInProject(
                    project.projectId(), HttpMethod.POST, "/api/v1/sources", editor.token(), body);
            assertThat(createResp.getStatusCode()).as("create " + privateHost).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(createResp.getBody().at("/error/code").asText())
                    .isEqualTo(SshTargetPolicy.CODE_TARGET_NOT_ALLOWED);

            ResponseEntity<JsonNode> testConfigResp = exchangeInProject(
                    project.projectId(), HttpMethod.POST, "/api/v1/sources/test-config", editor.token(), body);
            assertThat(testConfigResp.getStatusCode()).as("test-config " + privateHost).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(testConfigResp.getBody().at("/error/code").asText())
                    .isEqualTo(SshTargetPolicy.CODE_TARGET_NOT_ALLOWED);
        }

        // Create a valid (disabled) public source, then verify update and test-override reject private targets
        ResponseEntity<JsonNode> created = exchangeInProject(
                project.projectId(), HttpMethod.POST, "/api/v1/sources", editor.token(),
                sourceBody("SSH", Map.of(
                        "host", "93.184.216.34", "port", "22", "username", "deploy",
                        "password", "pw", "hostKeyFingerprint", FP_A,
                        "mode", "file", "logFilePath", "/var/log/app.log")));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long sourceId = created.getBody().at("/data/id").asLong();

        Map<String, Object> privateUpdate = sourceBody("SSH", Map.of(
                "host", "169.254.169.254", "port", "22", "username", "deploy",
                "password", "fresh-pw", "hostKeyFingerprint", FP_A,
                "mode", "file", "logFilePath", "/var/log/app.log"));

        ResponseEntity<JsonNode> updateResp = exchangeInProject(
                project.projectId(), HttpMethod.PUT, "/api/v1/sources/" + sourceId, editor.token(), privateUpdate);
        assertThat(updateResp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(updateResp.getBody().at("/error/code").asText())
                .isEqualTo(SshTargetPolicy.CODE_TARGET_NOT_ALLOWED);

        ResponseEntity<JsonNode> testOverrideResp = exchangeInProject(
                project.projectId(), HttpMethod.POST, "/api/v1/sources/" + sourceId + "/test",
                editor.token(), privateUpdate);
        assertThat(testOverrideResp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(testOverrideResp.getBody().at("/error/code").asText())
                .isEqualTo(SshTargetPolicy.CODE_TARGET_NOT_ALLOWED);
    }

    @Test
    void rateLimitsSourceConnectionTestsPerUserAndProjectWithRetryAfter() {
        User dedicatedEditor = tenants.projectMember(project, "EDITOR");
        Map<String, Object> fastHttpTest = Map.of(
                "name", "http-test", "type", "HTTP", "config", "{}", "enabled", false);

        ResponseEntity<JsonNode> last = null;
        for (int i = 0; i < 25; i++) {
            last = exchangeInProject(
                    project.projectId(), HttpMethod.POST, "/api/v1/sources/test-config",
                    dedicatedEditor.token(), fastHttpTest);
            if (last.getStatusCode() == HttpStatus.TOO_MANY_REQUESTS) {
                break;
            }
            assertThat(last.getStatusCode()).isEqualTo(HttpStatus.OK);
        }

        assertThat(last).isNotNull();
        assertThat(last.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(last.getHeaders().getFirst("Retry-After")).isNotBlank();
        assertThat(last.getBody().at("/error/code").asText()).isEqualTo("RATE_LIMITED");

        // Another user in the same project is not affected by dedicatedEditor's rate limit.
        ResponseEntity<JsonNode> otherUserResp = exchangeInProject(
                project.projectId(), HttpMethod.POST, "/api/v1/sources/test-config",
                editor.token(), fastHttpTest);
        assertThat(otherUserResp.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    private static Map<String, Object> sourceBody(String type, Map<String, String> config) throws Exception {
        return Map.of(
                "name", "prod-ssh",
                "type", type,
                "config", JSON.writeValueAsString(config),
                "enabled", false);
    }
}
