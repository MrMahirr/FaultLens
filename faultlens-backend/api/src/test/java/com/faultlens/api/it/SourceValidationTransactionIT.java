package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import com.faultlens.api.it.TenantFixture.User;
import com.faultlens.api.security.JwtService;
import com.faultlens.collector.adapter.SshTargetPolicy;
import com.faultlens.collector.mapper.SourceConfigSecrets;
import com.faultlens.common.crypto.SecretAad;
import com.faultlens.common.crypto.SecretCipher;
import com.faultlens.common.tenant.TenantScope;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Resolving an SSH host can take as long as a dead name server: the real beans must hold no database
 * connection then, and must not save a row that changed while they waited.
 */
class SourceValidationTransactionIT extends AbstractIntegrationTest {
    private static final String SOURCES = "/api/v1/sources";
    private static final ObjectMapper JSON = new ObjectMapper();

    private final JdbcTemplate owner = ownerJdbc();
    @Autowired
    private JwtService jwt;
    @Autowired
    private SecretCipher cipher;
    @MockitoSpyBean
    private SshTargetPolicy targets;

    private TenantFixture tenants;
    private TenantScope project;
    private User editor;

    @BeforeEach
    void setUp() {
        tenants = new TenantFixture(owner, jwt);
        project = tenants.project(tenants.workspace());
        editor = tenants.projectMember(project, "EDITOR");
    }

    @AfterEach
    void tearDown() {
        owner.update("DELETE FROM log_sources WHERE project_id = ?", project.projectId());
        tenants.cleanUp();
    }

    @Test
    void noTransactionOrConnectionIsHeldWhileTheHostIsResolved() throws Exception {
        List<String> held = new CopyOnWriteArrayList<>();
        whileResolving(() -> held.add(TransactionSynchronizationManager.isActualTransactionActive() + " "
                + TransactionSynchronizationManager.getResourceMap()));

        ResponseEntity<JsonNode> created = send(HttpMethod.POST, SOURCES, body("pw"));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long source = created.getBody().at("/data/id").asLong();
        assertThat(send(HttpMethod.PUT, SOURCES + "/" + source, body(SourceConfigSecrets.MASK)).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(storedPassword(source)).as("the stored password was kept").isEqualTo("pw");
        whileResolvingThenRefuse(() -> held.add(TransactionSynchronizationManager.isActualTransactionActive() + " "
                + TransactionSynchronizationManager.getResourceMap()));
        assertThat(send(HttpMethod.POST, SOURCES + "/" + source + "/enable", null).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);

        assertThat(held).as("create, update, enable").containsExactly("false {}", "false {}", "false {}");
    }

    @Test
    void aTargetThatChangedWhileTheOldOneWasResolvedIsNotEnabled() throws Exception {
        long source = send(HttpMethod.POST, SOURCES, body("pw")).getBody().at("/data/id").asLong();
        whileResolving(() -> owner.update("UPDATE log_sources SET config = jsonb_set(config, '{host}', '\"10.0.0.5\"') "
                + "WHERE id = ?", source));

        assertChanged(send(HttpMethod.POST, SOURCES + "/" + source + "/enable", null));

        assertThat(owner.queryForObject("SELECT enabled FROM log_sources WHERE id = ?", Boolean.class, source)).isFalse();
    }

    @Test
    void anEditThatWasMergedWithAnOldRowIsNotSaved() throws Exception {
        long source = send(HttpMethod.POST, SOURCES, body("pw")).getBody().at("/data/id").asLong();
        whileResolving(() -> owner.update("UPDATE log_sources SET config = jsonb_set(config, '{password}', '\"rotated\"') "
                + "WHERE id = ?", source));

        assertChanged(send(HttpMethod.PUT, SOURCES + "/" + source, body(SourceConfigSecrets.MASK)));

        assertThat(config(source)).contains("rotated");
    }

    private void whileResolving(Runnable work) {
        doAnswer(call -> {
            work.run();
            return call.callRealMethod();
        }).when(targets).resolveAndRequireAllowed(any(), any());
    }

    /** So that enabling does not start a stream to a real address. */
    private void whileResolvingThenRefuse(Runnable work) {
        doAnswer(call -> {
            work.run();
            call.getRawArguments()[0] = "127.0.0.1";
            return call.callRealMethod();
        }).when(targets).resolveAndRequireAllowed(any(), any());
    }

    private ResponseEntity<JsonNode> send(HttpMethod method, String path, Object body) {
        return exchangeInProject(project.projectId(), method, path, editor.token(), body);
    }

    private static void assertChanged(ResponseEntity<JsonNode> response) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody().at("/error/code").asText()).isEqualTo("SOURCE_CHANGED");
    }

    private static Map<String, Object> body(String password) throws Exception {
        return Map.of("name", "validation-it", "type", "SSH", "enabled", false, "config", JSON.writeValueAsString(
                Map.of("host", "93.184.216.34", "port", "22", "username", "deploy", "password", password,
                        "hostKeyFingerprint", "SHA256:47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU",
                        "mode", "file", "logFilePath", "/var/log/app.log")));
    }

    private String storedPassword(long source) throws Exception {
        String stored = JSON.readTree(config(source)).path("password").asText();
        assertThat(SecretCipher.isEncrypted(stored)).as("the password is encrypted at rest").isTrue();
        return cipher.decrypt(stored, SecretAad.logSource(project.projectId(), "password"));
    }

    private String config(long source) {
        return owner.queryForObject("SELECT config::text FROM log_sources WHERE id = ?", String.class, source);
    }
}
