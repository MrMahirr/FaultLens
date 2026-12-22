package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.faultlens.api.it.TenantFixture.User;
import com.faultlens.api.notification.NotificationSettingsSecrets;
import com.faultlens.api.notification.ProjectAudience;
import com.faultlens.api.notification.ProjectAudienceLoader;
import com.faultlens.api.notification.Recipient;
import com.faultlens.api.security.JwtService;
import com.faultlens.api.security.SecretReencryptionJob;
import com.faultlens.api.security.SecretReencryptionJob.ReencryptionSummary;
import com.faultlens.collector.adapter.LocalFilePathPolicy;
import com.faultlens.collector.adapter.SshTargetPolicy;
import com.faultlens.collector.config.CollectorProperties;
import com.faultlens.collector.dto.LogSourceUpdateRequest;
import com.faultlens.collector.mapper.LogSourceMapper;
import com.faultlens.collector.mapper.SourceConfigSecrets;
import com.faultlens.collector.model.LogSource;
import com.faultlens.collector.repository.LogSourceRepository;
import com.faultlens.collector.service.CollectorOrchestrator;
import com.faultlens.collector.service.LogSourceService;
import com.faultlens.common.crypto.SecretAad;
import com.faultlens.common.crypto.SecretCipher;
import com.faultlens.common.crypto.SecretDecryptionException;
import com.faultlens.common.enums.LogSourceType;
import com.faultlens.common.exception.ConflictException;
import com.faultlens.common.tenant.HostSourcePermissions;
import com.faultlens.common.tenant.ProjectLiveness;
import com.faultlens.common.tenant.SourceQuota;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.common.tenant.TenantScope;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * End-to-end tests for at-rest encryption of stored secrets (P11 / 22A):
 * <ul>
 *   <li>No plain secrets stored in {@code log_sources.config} or {@code notification_settings};</li>
 *   <li>API masking, {@code restoreMasked}, and {@code 409 SOURCE_CHANGED} keep working on plain text;</li>
 *   <li>{@link SecretReencryptionJob} converts plain rows idempotently and handles key rotation;</li>
 *   <li>Copied/undecryptable secrets fail closed ({@code SECRET_UNREADABLE} on the source card,
 *       skipped notification channel) without affecting healthy sources or channels.</li>
 * </ul>
 */
class SecretEncryptionIT extends AbstractIntegrationTest {
    private static final String FP_A = "SHA256:47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU";
    private static final String SAMPLE_PEM =
            "-----BEGIN OPENSSH PRIVATE KEY-----\nTESTKEYMATERIAL1234567890\n-----END OPENSSH PRIVATE KEY-----\n";
    private static final String MASK = SourceConfigSecrets.MASK;
    /** Matches application-test.yml (k1). */
    private static final String KEY_1_B64 = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=";
    private static final String KEY_2_B64 = Base64.getEncoder()
            .encodeToString("fedcba9876543210fedcba9876543210".getBytes(StandardCharsets.UTF_8));
    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired
    private JwtService jwt;
    @Autowired
    private LogSourceRepository logSourceRepository;
    @Autowired
    private LogSourceService logSourceService;
    @Autowired
    private LogSourceMapper logSourceMapper;
    @Autowired
    private LocalFilePathPolicy localFilePathPolicy;
    @Autowired
    private CollectorOrchestrator orchestrator;
    @Autowired
    private CollectorProperties collectorProperties;
    @Autowired
    private HostSourcePermissions hostSourcePermissions;
    @Autowired
    private ProjectLiveness projectLiveness;
    @Autowired
    private SourceQuota sourceQuota;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private JdbcTemplate appJdbc;
    @Autowired
    private SecretCipher secretCipher;
    @Autowired
    private SecretReencryptionJob reencryptionJob;
    @Autowired
    private ProjectAudienceLoader audienceLoader;

    private final JdbcTemplate owner = ownerJdbc();
    private final List<Long> workspaces = new ArrayList<>();
    private final List<Long> projectIds = new ArrayList<>();
    private TenantFixture tenants;

    @BeforeEach
    void setUp() {
        tenants = new TenantFixture(owner, jwt);
    }

    @AfterEach
    void tearDown() {
        for (Long projectId : projectIds) {
            owner.update("DELETE FROM log_sources WHERE project_id = ?", projectId);
        }
        orchestrator.reconcile();
        tenants.cleanUp();
        for (Long workspaceId : workspaces) {
            owner.update("DELETE FROM workspaces WHERE id = ?", workspaceId);
        }
    }

    @Test
    void savingSshSourceAndNotificationSettingsEncryptsSecretsAtRestWhileApiMasksAndRestores() throws Exception {
        TenantScope project = newProject();
        User editor = tenants.projectMember(project, "EDITOR");

        String plainPassword = "ssh-plain-password-" + UUID.randomUUID();
        String plainPassphrase = "ssh-plain-passphrase-" + UUID.randomUUID();
        String initialConfig = JSON.writeValueAsString(sshConfigMap(
                "93.184.216.34", plainPassword, SAMPLE_PEM, plainPassphrase, "/var/log/app.log"));

        ResponseEntity<JsonNode> created = exchangeInProject(
                project.projectId(), HttpMethod.POST, "/api/v1/sources", editor.token(),
                Map.of("name", "enc-ssh", "type", "SSH", "config", initialConfig, "enabled", false));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long sourceId = created.getBody().at("/data/id").asLong();

        // API response masks secrets and never leaks plain text or ciphertext.
        JsonNode createdConfigNode = JSON.readTree(created.getBody().at("/data/config").asText());
        assertThat(createdConfigNode.get("password").asText()).isEqualTo(MASK);
        assertThat(createdConfigNode.get("privateKey").asText()).isEqualTo(MASK);
        assertThat(createdConfigNode.get("passphrase").asText()).isEqualTo(MASK);
        assertThat(createdConfigNode.get("host").asText()).isEqualTo("93.184.216.34");

        // Raw DB column holds ciphertext for secret fields and readable plain text for non-secret fields.
        String rawStoredBefore = rawSourceConfig(sourceId);
        assertThat(rawStoredBefore)
                .doesNotContain(plainPassword)
                .doesNotContain(plainPassphrase)
                .doesNotContain("TESTKEYMATERIAL1234567890");
        JsonNode storedNodeBefore = JSON.readTree(rawStoredBefore);
        assertThat(storedNodeBefore.get("password").asText()).startsWith("enc:v1:k1:");
        assertThat(storedNodeBefore.get("privateKey").asText()).startsWith("enc:v1:k1:");
        assertThat(storedNodeBefore.get("passphrase").asText()).startsWith("enc:v1:k1:");
        assertThat(storedNodeBefore.get("host").asText()).isEqualTo("93.184.216.34");
        assertThat(storedNodeBefore.get("username").asText()).isEqualTo("deploy");
        assertThat(storedNodeBefore.get("hostKeyFingerprint").asText()).isEqualTo(FP_A);

        // Update with masked secrets preserves original plain secrets and writes fresh ciphertexts.
        String updateConfig = JSON.writeValueAsString(sshConfigMap(
                "93.184.216.34", MASK, MASK, MASK, "/var/log/rotated.log"));
        ResponseEntity<JsonNode> updated = exchangeInProject(
                project.projectId(), HttpMethod.PUT, "/api/v1/sources/" + sourceId, editor.token(),
                Map.of("name", "enc-ssh", "type", "SSH", "config", updateConfig, "enabled", false));
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);

        String rawStoredAfter = rawSourceConfig(sourceId);
        JsonNode storedNodeAfter = JSON.readTree(rawStoredAfter);
        assertThat(rawStoredAfter)
                .doesNotContain(plainPassword)
                .doesNotContain(plainPassphrase)
                .doesNotContain("TESTKEYMATERIAL1234567890")
                .contains("/var/log/rotated.log");
        assertThat(storedNodeAfter.get("password").asText())
                .startsWith("enc:v1:k1:")
                .isNotEqualTo(storedNodeBefore.get("password").asText());

        LogSource loaded = TenantContext.runAs(project.workspaceId(), project.projectId(),
                () -> logSourceService.get(sourceId));
        JsonNode decryptedNode = JSON.readTree(loaded.getConfig());
        assertThat(decryptedNode.get("password").asText()).isEqualTo(plainPassword);
        assertThat(decryptedNode.get("privateKey").asText()).isEqualTo(SAMPLE_PEM);
        assertThat(decryptedNode.get("passphrase").asText()).isEqualTo(plainPassphrase);
        assertThat(decryptedNode.get("logFilePath").asText()).isEqualTo("/var/log/rotated.log");

        // Notification settings: save long URLs (verifying V48 widened TEXT columns) and verify raw DB is encrypted.
        String slackUrl = "https://hooks.slack.com/services/T00000000/B00000000/" + "s".repeat(380);
        String webhookUrl = "https://93.184.216.34/webhooks/" + "w".repeat(380);
        ResponseEntity<JsonNode> savedNotif = exchange(HttpMethod.PUT, "/api/v1/settings/notifications", editor.token(),
                Map.of("email_enabled", true, "slack_enabled", true, "slack_webhook", slackUrl,
                        "webhook_enabled", true, "webhook_url", webhookUrl,
                        "push_enabled", false, "mobile_enabled", false));
        assertThat(savedNotif.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(savedNotif.getBody().at("/data/slack_webhook").asText()).isEqualTo(slackUrl);
        assertThat(savedNotif.getBody().at("/data/webhook_url").asText()).isEqualTo(webhookUrl);

        Map<String, Object> rawNotif = owner.queryForMap(
                "SELECT slack_webhook, webhook_url FROM notification_settings WHERE user_id = ?", editor.id());
        assertThat((String) rawNotif.get("slack_webhook"))
                .startsWith("enc:v1:k1:")
                .doesNotContain("hooks.slack.com");
        assertThat((String) rawNotif.get("webhook_url"))
                .startsWith("enc:v1:k1:")
                .doesNotContain("93.184.216.34");

        // GET returns decrypted plain text without mutating DB to plain text.
        ResponseEntity<JsonNode> fetchedNotif = get("/api/v1/settings/notifications", editor.token());
        assertThat(fetchedNotif.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(fetchedNotif.getBody().at("/data/slack_webhook").asText()).isEqualTo(slackUrl);
        assertThat(fetchedNotif.getBody().at("/data/webhook_url").asText()).isEqualTo(webhookUrl);

        Map<String, Object> rawNotifAfterGet = owner.queryForMap(
                "SELECT slack_webhook, webhook_url FROM notification_settings WHERE user_id = ?", editor.id());
        assertThat(rawNotifAfterGet).isEqualTo(rawNotif);
    }

    @Test
    void sourceChangedComparisonWorksOnPlainTextDespiteFreshNonces() throws Exception {
        TenantScope project = newProject();
        User editor = tenants.projectMember(project, "EDITOR");

        String initialConfig = JSON.writeValueAsString(sshConfigMap(
                "93.184.216.34", "pw-initial", null, null, "/var/log/a.log"));
        ResponseEntity<JsonNode> created = exchangeInProject(
                project.projectId(), HttpMethod.POST, "/api/v1/sources", editor.token(),
                Map.of("name", "race-ssh", "type", "SSH", "config", initialConfig, "enabled", false));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long sourceId = created.getBody().at("/data/id").asLong();

        // 1. A concurrent change of the stored password between read and write must fail with 409 SOURCE_CHANGED.
        AtomicBoolean mutatedToDifferentPassword = new AtomicBoolean(false);
        LogSourceService conflictService = serviceWithResolveHook(() -> {
            if (mutatedToDifferentPassword.compareAndSet(false, true)) {
                String changedPlain = JSON.writeValueAsString(sshConfigMap(
                        "93.184.216.34", "pw-concurrently-changed", null, null, "/var/log/a.log"));
                String changedEncrypted = SourceConfigSecrets.encryptSecrets(
                        changedPlain, project.projectId(), secretCipher);
                owner.update("UPDATE log_sources SET config = ?::jsonb WHERE id = ?", changedEncrypted, sourceId);
            }
        });

        LogSourceUpdateRequest maskedEdit = LogSourceUpdateRequest.builder()
                .name("race-ssh")
                .type(LogSourceType.SSH)
                .config(JSON.writeValueAsString(sshConfigMap("93.184.216.34", MASK, null, null, "/var/log/b.log")))
                .enabled(false)
                .build();

        assertThatThrownBy(() -> TenantContext.runAs(project.workspaceId(), project.projectId(),
                () -> conflictService.update(sourceId, maskedEdit)))
                .isInstanceOf(ConflictException.class)
                .hasFieldOrPropertyWithValue("errorCode", LogSourceService.CODE_SOURCE_CHANGED);

        // 2. Re-encrypting the row with a fresh nonce for the SAME plain password must NOT trigger SOURCE_CHANGED.
        AtomicBoolean reencryptedSamePassword = new AtomicBoolean(false);
        LogSourceService samePlaintextService = serviceWithResolveHook(() -> {
            if (reencryptedSamePassword.compareAndSet(false, true)) {
                String samePlain = JSON.writeValueAsString(sshConfigMap(
                        "93.184.216.34", "pw-concurrently-changed", null, null, "/var/log/a.log"));
                String freshNonceEncrypted = SourceConfigSecrets.encryptSecrets(
                        samePlain, project.projectId(), secretCipher);
                owner.update("UPDATE log_sources SET config = ?::jsonb WHERE id = ?", freshNonceEncrypted, sourceId);
            }
        });

        LogSource updated = TenantContext.runAs(project.workspaceId(), project.projectId(),
                () -> samePlaintextService.update(sourceId, maskedEdit));
        assertThat(JSON.readTree(updated.getConfig()).get("password").asText()).isEqualTo("pw-concurrently-changed");
        assertThat(JSON.readTree(updated.getConfig()).get("logFilePath").asText()).isEqualTo("/var/log/b.log");
    }

    @Test
    void reencryptionJobConvertsExistingPlainRowsAndRunningItTwiceChangesNothing() throws Exception {
        TenantScope project = newProject();
        User user = tenants.projectMember(project, "EDITOR");

        String plainPass = "legacy-plain-ssh-pass";
        String plainConfig = JSON.writeValueAsString(sshConfigMap(
                "93.184.216.34", plainPass, null, null, "/var/log/legacy.log"));
        long sourceId = owner.queryForObject(
                "INSERT INTO log_sources (workspace_id, project_id, name, type, config, enabled) "
                        + "VALUES (?, ?, 'legacy-ssh', 'SSH', ?::jsonb, false) RETURNING id",
                Long.class, project.workspaceId(), project.projectId(), plainConfig);

        String plainSlack = "https://hooks.slack.com/services/T111/B222/legacyPlainSlack";
        String plainWebhook = "https://93.184.216.34/hooks/legacyPlainWebhook";
        owner.update("""
                INSERT INTO notification_settings
                       (user_id, email_enabled, slack_enabled, slack_webhook, webhook_enabled, webhook_url,
                        push_enabled, mobile_enabled, updated_at)
                VALUES (?, true, true, ?, true, ?, false, false, now())
                """, user.id(), plainSlack, plainWebhook);

        ReencryptionSummary first = reencryptionJob.reencryptAll();
        assertThat(first.logSources().updated()).isGreaterThanOrEqualTo(1);
        assertThat(first.notificationSettings().updated()).isGreaterThanOrEqualTo(1);

        String encryptedSourceAfterFirst = rawSourceConfig(sourceId);
        assertThat(encryptedSourceAfterFirst).doesNotContain(plainPass);
        assertThat(JSON.readTree(encryptedSourceAfterFirst).get("password").asText()).startsWith("enc:v1:k1:");

        Map<String, Object> encryptedNotifAfterFirst = owner.queryForMap(
                "SELECT slack_webhook, webhook_url FROM notification_settings WHERE user_id = ?", user.id());
        assertThat((String) encryptedNotifAfterFirst.get("slack_webhook"))
                .startsWith("enc:v1:k1:").doesNotContain(plainSlack);
        assertThat((String) encryptedNotifAfterFirst.get("webhook_url"))
                .startsWith("enc:v1:k1:").doesNotContain(plainWebhook);

        // Second run is a complete no-op (ciphertexts stay byte-for-byte identical).
        ReencryptionSummary second = reencryptionJob.reencryptAll();
        assertThat(second.logSources().updated()).isZero();
        assertThat(second.notificationSettings().updated()).isZero();
        assertThat(rawSourceConfig(sourceId)).isEqualTo(encryptedSourceAfterFirst);
        assertThat(owner.queryForMap(
                "SELECT slack_webhook, webhook_url FROM notification_settings WHERE user_id = ?", user.id()))
                .isEqualTo(encryptedNotifAfterFirst);

        // Decrypted reads still return the original plain text.
        LogSource loaded = TenantContext.runAs(project.workspaceId(), project.projectId(),
                () -> logSourceService.get(sourceId));
        assertThat(JSON.readTree(loaded.getConfig()).get("password").asText()).isEqualTo(plainPass);
        ResponseEntity<JsonNode> notifResp = get("/api/v1/settings/notifications", user.token());
        assertThat(notifResp.getBody().at("/data/slack_webhook").asText()).isEqualTo(plainSlack);
        assertThat(notifResp.getBody().at("/data/webhook_url").asText()).isEqualTo(plainWebhook);
    }

    @Test
    void copiedCiphertextInAnotherProjectReportsSecretUnreadableWhileHealthySourceKeepsRunning() throws Exception {
        TenantScope projectA = newProject();
        TenantScope projectB = newProject();
        tenants.allowHostSources(projectB.workspaceId(), true);
        User ownerA = tenants.workspaceMember(projectA.workspaceId(), "OWNER");
        User ownerB = tenants.workspaceMember(projectB.workspaceId(), "OWNER");

        // Save an SSH source in project A (encrypted with AAD log_source:<projectA>:password).
        String configA = JSON.writeValueAsString(sshConfigMap(
                "93.184.216.34", "project-a-only-secret", null, null, "/var/log/a.log"));
        ResponseEntity<JsonNode> createdA = exchangeInProject(
                projectA.projectId(), HttpMethod.POST, "/api/v1/sources", ownerA.token(),
                Map.of("name", "src-a", "type", "SSH", "config", configA, "enabled", false));
        assertThat(createdA.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long sourceAId = createdA.getBody().at("/data/id").asLong();
        String rawEncryptedConfigA = rawSourceConfig(sourceAId);

        // Copy project A's encrypted config into an enabled source in project B.
        long copiedSourceBId = owner.queryForObject(
                "INSERT INTO log_sources (workspace_id, project_id, name, type, config, enabled) "
                        + "VALUES (?, ?, 'copied-ssh', 'SSH', ?::jsonb, true) RETURNING id",
                Long.class, projectB.workspaceId(), projectB.projectId(), rawEncryptedConfigA);

        // Add a healthy enabled LOCAL_FILE source in project B to prove other sources keep running.
        Path tempLog = Files.createTempFile("faultlens-secret-it-", ".log");
        tempLog.toFile().deleteOnExit();
        ResponseEntity<JsonNode> createdHealthy = exchangeInProject(
                projectB.projectId(), HttpMethod.POST, "/api/v1/sources", ownerB.token(),
                Map.of("name", "healthy-file", "type", "LOCAL_FILE",
                        "config", JSON.writeValueAsString(Map.of("logFilePath", tempLog.toString())),
                        "enabled", true));
        assertThat(createdHealthy.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long healthySourceBId = createdHealthy.getBody().at("/data/id").asLong();

        orchestrator.reconcile();

        assertThat(orchestrator.isStreaming(copiedSourceBId)).isFalse();
        assertThat(orchestrator.isStreaming(healthySourceBId)).isTrue();

        Map<String, Object> copiedHealth = owner.queryForMap(
                "SELECT status, last_error FROM log_sources WHERE id = ?", copiedSourceBId);
        assertThat(copiedHealth.get("status")).isEqualTo("ERROR");
        assertThat((String) copiedHealth.get("last_error")).startsWith(SourceConfigSecrets.CODE_SECRET_UNREADABLE + ":");

        // Listing project B still succeeds and shows SECRET_UNREADABLE on the broken source's card.
        ResponseEntity<JsonNode> listB = exchangeInProject(
                projectB.projectId(), HttpMethod.GET, "/api/v1/sources", ownerB.token(), null);
        assertThat(listB.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode copiedCard = findById(listB.getBody().at("/data"), copiedSourceBId);
        assertThat(copiedCard).isNotNull();
        assertThat(copiedCard.at("/health").asText()).isEqualTo("ERROR");
        assertThat(copiedCard.at("/last_error").asText()).startsWith(SourceConfigSecrets.CODE_SECRET_UNREADABLE + ":");
        assertThat(copiedCard.at("/status").asText()).isEqualTo("WARNING");
        assertThat(JSON.readTree(copiedCard.at("/config").asText()).get("password").asText()).isEqualTo(MASK);

        // Notification settings: copy ownerA's encrypted Slack webhook into ownerB's row (wrong userId AAD).
        String slackA = "https://hooks.slack.com/services/T1/B1/ownerASecret";
        String webhookB = "https://93.184.216.34/hooks/ownerBValidWebhook";
        assertThat(exchange(HttpMethod.PUT, "/api/v1/settings/notifications", ownerA.token(),
                Map.of("email_enabled", true, "slack_enabled", true, "slack_webhook", slackA,
                        "webhook_enabled", false, "push_enabled", false, "mobile_enabled", false))
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(exchange(HttpMethod.PUT, "/api/v1/settings/notifications", ownerB.token(),
                Map.of("email_enabled", true, "slack_enabled", false,
                        "webhook_enabled", true, "webhook_url", webhookB,
                        "push_enabled", false, "mobile_enabled", false))
                .getStatusCode()).isEqualTo(HttpStatus.OK);

        String encryptedSlackA = owner.queryForObject(
                "SELECT slack_webhook FROM notification_settings WHERE user_id = ?", String.class, ownerA.id());
        owner.update("UPDATE notification_settings SET slack_enabled = true, slack_webhook = ? WHERE user_id = ?",
                encryptedSlackA, ownerB.id());
        tenants.joinProject(ownerA, projectB, "VIEWER");

        ProjectAudience audience = audienceLoader.load(projectB.projectId());
        Recipient recipientA = audience.recipients().stream()
                .filter(r -> r.settings().getUserId().equals(ownerA.id())).findFirst().orElseThrow();
        Recipient recipientB = audience.recipients().stream()
                .filter(r -> r.settings().getUserId().equals(ownerB.id())).findFirst().orElseThrow();

        assertThat(recipientA.settings().getSlackWebhook()).isEqualTo(slackA);
        assertThat(recipientB.settings().getSlackWebhook()).isNull();
        assertThat(recipientB.settings().getWebhookUrl()).isEqualTo(webhookB);
    }

    @Test
    void keyRotationReencryptsSecretsToNewKeyIdAndOldKeyOnlyDecryptsBeforeRotation() throws Exception {
        TenantScope project = newProject();
        User user = tenants.projectMember(project, "EDITOR");

        String plainPassword = "rotate-ssh-secret-" + UUID.randomUUID();
        ResponseEntity<JsonNode> created = exchangeInProject(
                project.projectId(), HttpMethod.POST, "/api/v1/sources", user.token(),
                Map.of("name", "rot-ssh", "type", "SSH",
                        "config", JSON.writeValueAsString(sshConfigMap(
                                "93.184.216.34", plainPassword, null, null, "/var/log/rot.log")),
                        "enabled", false));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long sourceId = created.getBody().at("/data/id").asLong();

        String plainSlack = "https://hooks.slack.com/services/T9/B9/rotateSlackSecret";
        String plainWebhook = "https://93.184.216.34/hooks/rotateWebhookSecret";
        assertThat(exchange(HttpMethod.PUT, "/api/v1/settings/notifications", user.token(),
                Map.of("email_enabled", true, "slack_enabled", true, "slack_webhook", plainSlack,
                        "webhook_enabled", true, "webhook_url", plainWebhook,
                        "push_enabled", false, "mobile_enabled", false))
                .getStatusCode()).isEqualTo(HttpStatus.OK);

        SecretCipher rotatedCipher = SecretCipher.fromConfig(KEY_2_B64, "k2", "k1:" + KEY_1_B64, false);
        SecretReencryptionJob rotatedJob = new SecretReencryptionJob(
                appJdbc, new TransactionTemplate(transactionManager), rotatedCipher);
        try {
            ReencryptionSummary summary = rotatedJob.reencryptAll();
            assertThat(summary.logSources().updated()).isGreaterThanOrEqualTo(1);
            assertThat(summary.notificationSettings().updated()).isGreaterThanOrEqualTo(1);

            // Raw DB values are now encrypted with k2 and unreadable by the k1-only cipher.
            String encPassword = JSON.readTree(rawSourceConfig(sourceId)).get("password").asText();
            assertThat(encPassword).startsWith("enc:v1:k2:").doesNotContain(plainPassword);
            assertThat(rotatedCipher.decrypt(encPassword, SecretAad.logSource(project.projectId(), "password")))
                    .isEqualTo(plainPassword);
            assertThatThrownBy(() -> secretCipher.decrypt(
                    encPassword, SecretAad.logSource(project.projectId(), "password")))
                    .isInstanceOf(SecretDecryptionException.class);

            Map<String, Object> notif = owner.queryForMap(
                    "SELECT slack_webhook, webhook_url FROM notification_settings WHERE user_id = ?", user.id());
            String encSlack = (String) notif.get("slack_webhook");
            String encWebhook = (String) notif.get("webhook_url");
            assertThat(encSlack).startsWith("enc:v1:k2:").doesNotContain(plainSlack);
            assertThat(encWebhook).startsWith("enc:v1:k2:").doesNotContain(plainWebhook);
            assertThat(rotatedCipher.decrypt(encSlack,
                    SecretAad.notificationSettings(user.id(), NotificationSettingsSecrets.COLUMN_SLACK_WEBHOOK)))
                    .isEqualTo(plainSlack);
            assertThat(rotatedCipher.decrypt(encWebhook,
                    SecretAad.notificationSettings(user.id(), NotificationSettingsSecrets.COLUMN_WEBHOOK_URL)))
                    .isEqualTo(plainWebhook);

            // Second run with the rotated key changes nothing.
            ReencryptionSummary second = rotatedJob.reencryptAll();
            assertThat(second.logSources().updated()).isZero();
            assertThat(second.notificationSettings().updated()).isZero();
        } finally {
            // Restore any rows touched in the shared Testcontainers database back to k1 for other ITs.
            SecretCipher backToK1 = SecretCipher.fromConfig(KEY_1_B64, "k1", "k2:" + KEY_2_B64, false);
            new SecretReencryptionJob(appJdbc, new TransactionTemplate(transactionManager), backToK1).reencryptAll();
        }
    }

    @Test
    void reencryptionJobSkipsMalformedAndUndecryptableRowsAndTerminatesOverSmallBatches() throws Exception {
        TenantScope project = newProject();
        User user1 = tenants.projectMember(project, "EDITOR");
        User user2 = tenants.projectMember(project, "VIEWER");
        User user3 = tenants.projectMember(project, "VIEWER");

        // 1. Malformed row: secret keys hold an array and numbers/booleans (must not crash startup).
        String malformedConfig = "{\"host\":\"93.184.216.34\",\"password\":[1,2],\"passphrase\":42,\"token\":true}";
        long malformedId = owner.queryForObject(
                "INSERT INTO log_sources (workspace_id, project_id, name, type, config, enabled) "
                        + "VALUES (?, ?, 'malformed-ssh', 'SSH', ?::jsonb, false) RETURNING id",
                Long.class, project.workspaceId(), project.projectId(), malformedConfig);

        // 2. Undecryptable row with BOTH an undecryptable secret and a plain-text sibling secret (Finding 6).
        String brokenCiphertext = "enc:v1:missing:AAAAAAAAAAAAAAAAAAAAAA";
        String mixedConfig = JSON.writeValueAsString(sshConfigMap(
                "93.184.216.34", brokenCiphertext, null, "sibling-plain-passphrase", "/var/log/mixed.log"));
        long mixedId = owner.queryForObject(
                "INSERT INTO log_sources (workspace_id, project_id, name, type, config, enabled) "
                        + "VALUES (?, ?, 'mixed-ssh', 'SSH', ?::jsonb, false) RETURNING id",
                Long.class, project.workspaceId(), project.projectId(), mixedConfig);

        // 3. Three healthy plain-text rows so batchSize=2 spans at least 3 batches.
        List<Long> healthyIds = new ArrayList<>();
        for (int i = 1; i <= 3; i++) {
            String plainCfg = JSON.writeValueAsString(sshConfigMap(
                    "93.184.216.34", "batch-plain-pw-" + i, null, null, "/var/log/b" + i + ".log"));
            healthyIds.add(owner.queryForObject(
                    "INSERT INTO log_sources (workspace_id, project_id, name, type, config, enabled) "
                            + "VALUES (?, ?, ?, 'SSH', ?::jsonb, false) RETURNING id",
                    Long.class, project.workspaceId(), project.projectId(), "batch-ssh-" + i, plainCfg));
        }

        // Notification rows across multiple batches: one undecryptable Slack + plain webhook, two plain rows.
        owner.update("""
                INSERT INTO notification_settings
                       (user_id, email_enabled, slack_enabled, slack_webhook, webhook_enabled, webhook_url,
                        push_enabled, mobile_enabled, updated_at)
                VALUES (?, true, true, ?, true, ?, false, false, now())
                """, user1.id(), brokenCiphertext, "https://93.184.216.34/hooks/user1-plain");
        owner.update("""
                INSERT INTO notification_settings
                       (user_id, email_enabled, slack_enabled, slack_webhook, webhook_enabled, webhook_url,
                        push_enabled, mobile_enabled, updated_at)
                VALUES (?, true, true, ?, false, null, false, false, now())
                """, user2.id(), "https://hooks.slack.com/services/T2/B2/user2-plain");
        owner.update("""
                INSERT INTO notification_settings
                       (user_id, email_enabled, slack_enabled, slack_webhook, webhook_enabled, webhook_url,
                        push_enabled, mobile_enabled, updated_at)
                VALUES (?, true, true, ?, false, null, false, false, now())
                """, user3.id(), "https://hooks.slack.com/services/T3/B3/user3-plain");

        SecretReencryptionJob smallBatchJob = new SecretReencryptionJob(
                appJdbc, new TransactionTemplate(transactionManager), secretCipher, 2);

        ReencryptionSummary first = smallBatchJob.reencryptAll();
        assertThat(first.logSources().updated()).isGreaterThanOrEqualTo(4); // 3 healthy + 1 mixed sibling field
        assertThat(first.logSources().skipped()).isGreaterThanOrEqualTo(1);
        assertThat(first.notificationSettings().updated()).isGreaterThanOrEqualTo(3);
        assertThat(first.notificationSettings().skipped()).isGreaterThanOrEqualTo(1);

        // Legacy non-text scalars under secret keys are encrypted as their JSON text (decrypting as strings).
        JsonNode malformedAfter = JSON.readTree(rawSourceConfig(malformedId));
        assertThat(malformedAfter.get("password").isArray()).isTrue();
        assertThat(malformedAfter.get("password").get(0).asText()).startsWith("enc:v1:k1:");
        assertThat(malformedAfter.get("password").get(1).asText()).startsWith("enc:v1:k1:");
        assertThat(malformedAfter.get("passphrase").asText()).startsWith("enc:v1:k1:");
        assertThat(malformedAfter.get("token").asText()).startsWith("enc:v1:k1:");
        assertThat(secretCipher.decrypt(malformedAfter.get("password").get(0).asText(),
                SecretAad.logSource(project.projectId(), "password[0]"))).isEqualTo("1");
        assertThat(secretCipher.decrypt(malformedAfter.get("password").get(1).asText(),
                SecretAad.logSource(project.projectId(), "password[1]"))).isEqualTo("2");
        assertThat(secretCipher.decrypt(malformedAfter.get("passphrase").asText(),
                SecretAad.logSource(project.projectId(), "passphrase"))).isEqualTo("42");
        assertThat(secretCipher.decrypt(malformedAfter.get("token").asText(),
                SecretAad.logSource(project.projectId(), "token"))).isEqualTo("true");

        // Mixed row kept the undecryptable password byte-identical while encrypting the sibling plain-text passphrase.
        JsonNode mixedAfter = JSON.readTree(rawSourceConfig(mixedId));
        assertThat(mixedAfter.get("password").asText()).isEqualTo(brokenCiphertext);
        assertThat(mixedAfter.get("passphrase").asText())
                .startsWith("enc:v1:k1:")
                .doesNotContain("sibling-plain-passphrase");
        assertThat(secretCipher.decrypt(mixedAfter.get("passphrase").asText(),
                SecretAad.logSource(project.projectId(), "passphrase")))
                .isEqualTo("sibling-plain-passphrase");

        // All healthy rows across all batches were encrypted.
        for (int i = 0; i < healthyIds.size(); i++) {
            JsonNode node = JSON.readTree(rawSourceConfig(healthyIds.get(i)));
            assertThat(node.get("password").asText()).startsWith("enc:v1:k1:");
            assertThat(secretCipher.decrypt(node.get("password").asText(),
                    SecretAad.logSource(project.projectId(), "password")))
                    .isEqualTo("batch-plain-pw-" + (i + 1));
        }

        // Notification rows: broken Slack stayed intact while sibling plain webhook and other users' rows encrypted.
        Map<String, Object> u1Notif = owner.queryForMap(
                "SELECT slack_webhook, webhook_url FROM notification_settings WHERE user_id = ?", user1.id());
        assertThat(u1Notif.get("slack_webhook")).isEqualTo(brokenCiphertext);
        assertThat((String) u1Notif.get("webhook_url")).startsWith("enc:v1:k1:");

        // Second run with batchSize=2 terminates with 0 updates (does not re-select skipped rows forever).
        ReencryptionSummary second = smallBatchJob.reencryptAll();
        assertThat(second.logSources().updated()).isZero();
        assertThat(second.notificationSettings().updated()).isZero();
    }

    @Test
    void literalValueStartingWithEncryptedPrefixSentThroughApiIsReencryptedAndReadsBackVerbatim() throws Exception {
        TenantScope project = newProject();
        User editor = tenants.projectMember(project, "EDITOR");

        String literalPassword = "enc:v1:literal-password-from-client";
        String config = JSON.writeValueAsString(sshConfigMap(
                "93.184.216.34", literalPassword, null, null, "/var/log/lit.log"));

        ResponseEntity<JsonNode> created = exchangeInProject(
                project.projectId(), HttpMethod.POST, "/api/v1/sources", editor.token(),
                Map.of("name", "literal-enc-ssh", "type", "SSH", "config", config, "enabled", false));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long sourceId = created.getBody().at("/data/id").asLong();

        // Stored value in DB is encrypted with k1 (not stored verbatim as the literal string).
        String storedPassword = JSON.readTree(rawSourceConfig(sourceId)).get("password").asText();
        assertThat(storedPassword).startsWith("enc:v1:k1:").isNotEqualTo(literalPassword);

        // Reading through the service decrypts once and returns the exact literal string.
        LogSource loaded = TenantContext.runAs(project.workspaceId(), project.projectId(),
                () -> logSourceService.get(sourceId));
        assertThat(JSON.readTree(loaded.getConfig()).get("password").asText()).isEqualTo(literalPassword);

        // Updating with MASK keeps the literal string and re-encrypts with a fresh nonce.
        String updateCfg = JSON.writeValueAsString(sshConfigMap(
                "93.184.216.34", MASK, null, null, "/var/log/lit2.log"));
        ResponseEntity<JsonNode> updated = exchangeInProject(
                project.projectId(), HttpMethod.PUT, "/api/v1/sources/" + sourceId, editor.token(),
                Map.of("name", "literal-enc-ssh", "type", "SSH", "config", updateCfg, "enabled", false));
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        String storedAfterUpdate = JSON.readTree(rawSourceConfig(sourceId)).get("password").asText();
        assertThat(storedAfterUpdate).startsWith("enc:v1:k1:").isNotEqualTo(storedPassword);

        LogSource reloaded = TenantContext.runAs(project.workspaceId(), project.projectId(),
                () -> logSourceService.get(sourceId));
        assertThat(JSON.readTree(reloaded.getConfig()).get("password").asText()).isEqualTo(literalPassword);
    }

    @Test
    void disableOnUnreadableSourceLeavesStoredCiphertextByteIdenticalAndRepositoryEncryptsPlainSibling()
            throws Exception {
        TenantScope project = newProject();
        User editor = tenants.projectMember(project, "EDITOR");

        String unreadableCiphertext = "enc:v1:unknown-key:AAAAAAAAAAAAAAAAAAAAAA";
        String initialConfig = JSON.writeValueAsString(sshConfigMap(
                "93.184.216.34", unreadableCiphertext, null, null, "/var/log/unreadable.log"));
        long sourceId = owner.queryForObject(
                "INSERT INTO log_sources (workspace_id, project_id, name, type, config, enabled) "
                        + "VALUES (?, ?, 'unreadable-ssh', 'SSH', ?::jsonb, true) RETURNING id",
                Long.class, project.workspaceId(), project.projectId(), initialConfig);

        String storedPasswordBefore = JSON.readTree(rawSourceConfig(sourceId)).get("password").asText();
        assertThat(storedPasswordBefore).isEqualTo(unreadableCiphertext);

        ResponseEntity<JsonNode> disabled = exchangeInProject(
                project.projectId(), HttpMethod.POST, "/api/v1/sources/" + sourceId + "/disable",
                editor.token(), null);
        assertThat(disabled.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(disabled.getBody().at("/data/enabled").asBoolean()).isFalse();

        // Stored ciphertext is byte-for-byte identical after disable.
        String storedPasswordAfter = JSON.readTree(rawSourceConfig(sourceId)).get("password").asText();
        assertThat(storedPasswordAfter).isEqualTo(storedPasswordBefore);

        // Saving an unreadable source that also carries a plain-text secret encrypts the plain-text field
        // while keeping the existing enc:v1: ciphertext byte-identical (Finding 5).
        LogSource loaded = TenantContext.runAs(project.workspaceId(), project.projectId(),
                () -> logSourceRepository.findByIdAndProjectId(sourceId, project.projectId()).orElseThrow());
        assertThat(loaded.isSecretUnreadable()).isTrue();
        loaded.setConfig(JSON.writeValueAsString(sshConfigMap(
                "93.184.216.34", unreadableCiphertext, null, "newly-added-plain-passphrase", "/var/log/unreadable.log")));
        TenantContext.runAs(project.workspaceId(), project.projectId(), () -> logSourceRepository.save(loaded));

        JsonNode afterRepoSave = JSON.readTree(rawSourceConfig(sourceId));
        assertThat(afterRepoSave.get("password").asText()).isEqualTo(unreadableCiphertext);
        assertThat(afterRepoSave.get("passphrase").asText())
                .startsWith("enc:v1:k1:")
                .doesNotContain("newly-added-plain-passphrase");
        assertThat(secretCipher.decrypt(afterRepoSave.get("passphrase").asText(),
                SecretAad.logSource(project.projectId(), "passphrase")))
                .isEqualTo("newly-added-plain-passphrase");
    }

    @Test
    void unreadableNotificationWebhookIsReportedAndSurvivesPutThatTogglesAnotherSetting() {
        TenantScope project = newProject();
        User user = tenants.projectMember(project, "EDITOR");

        String validWebhook = "https://93.184.216.34/hooks/keep-me";
        String encryptedValidWebhook = secretCipher.encrypt(
                validWebhook, SecretAad.notificationSettings(user.id(), NotificationSettingsSecrets.COLUMN_WEBHOOK_URL));
        String unreadableSlackCiphertext = "enc:v1:missing-key:AAAAAAAAAAAAAAAAAAAAAA";

        owner.update("""
                INSERT INTO notification_settings
                       (user_id, email_enabled, slack_enabled, slack_webhook, webhook_enabled, webhook_url,
                        push_enabled, mobile_enabled, updated_at)
                VALUES (?, true, true, ?, true, ?, false, false, now())
                """, user.id(), unreadableSlackCiphertext, encryptedValidWebhook);

        // GET exposes slack_webhook_unreadable=true with null URL, while readable webhook_url works normally.
        ResponseEntity<JsonNode> fetched = get("/api/v1/settings/notifications", user.token());
        assertThat(fetched.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(fetched.getBody().at("/data/slack_webhook").isNull()).isTrue();
        assertThat(fetched.getBody().at("/data/slack_webhook_unreadable").asBoolean()).isTrue();
        assertThat(fetched.getBody().at("/data/webhook_url").asText()).isEqualTo(validWebhook);
        assertThat(fetched.getBody().at("/data/webhook_url_unreadable").asBoolean()).isFalse();

        // PUT toggling push_enabled with slack_webhook and webhook_url omitted (null) preserves both
        // the unreadable Slack ciphertext byte-identically and the readable generic webhook.
        ResponseEntity<JsonNode> toggledOmitted = exchange(HttpMethod.PUT, "/api/v1/settings/notifications", user.token(),
                Map.of("email_enabled", true, "slack_enabled", true,
                        "webhook_enabled", true,
                        "push_enabled", true, "mobile_enabled", false));
        assertThat(toggledOmitted.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(toggledOmitted.getBody().at("/data/push_enabled").asBoolean()).isTrue();
        assertThat(toggledOmitted.getBody().at("/data/slack_webhook").isNull()).isTrue();
        assertThat(toggledOmitted.getBody().at("/data/slack_webhook_unreadable").asBoolean()).isTrue();
        assertThat(toggledOmitted.getBody().at("/data/webhook_url").asText()).isEqualTo(validWebhook);
        assertThat(toggledOmitted.getBody().at("/data/webhook_url_unreadable").asBoolean()).isFalse();
        assertThat(owner.queryForObject(
                "SELECT slack_webhook FROM notification_settings WHERE user_id = ?", String.class, user.id()))
                .isEqualTo(unreadableSlackCiphertext);

        // PUT with explicit slack_webhook="" clears the unreadable ciphertext and resets the unreadable flag.
        ResponseEntity<JsonNode> clearedUnreadable = exchange(HttpMethod.PUT, "/api/v1/settings/notifications", user.token(),
                Map.of("email_enabled", true, "slack_enabled", false, "slack_webhook", "",
                        "webhook_enabled", true, "webhook_url", validWebhook,
                        "push_enabled", true, "mobile_enabled", true));
        assertThat(clearedUnreadable.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(clearedUnreadable.getBody().at("/data/mobile_enabled").asBoolean()).isTrue();
        assertThat(clearedUnreadable.getBody().at("/data/slack_webhook").isNull()).isTrue();
        assertThat(clearedUnreadable.getBody().at("/data/slack_webhook_unreadable").asBoolean()).isFalse();
        assertThat(owner.queryForObject(
                "SELECT slack_webhook FROM notification_settings WHERE user_id = ?", String.class, user.id()))
                .isNull();

        // Restore an unreadable Slack ciphertext to also verify replacement with a new valid URL works directly,
        // and verify explicit webhook_url="" clears a readable webhook.
        owner.update("UPDATE notification_settings SET slack_webhook = ? WHERE user_id = ?",
                unreadableSlackCiphertext, user.id());
        String replacementSlack = "https://hooks.slack.com/services/T123/B456/freshReplacement";
        ResponseEntity<JsonNode> replaced = exchange(HttpMethod.PUT, "/api/v1/settings/notifications", user.token(),
                Map.of("email_enabled", true, "slack_enabled", true, "slack_webhook", replacementSlack,
                        "webhook_enabled", false, "webhook_url", "",
                        "push_enabled", true, "mobile_enabled", true));
        assertThat(replaced.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(replaced.getBody().at("/data/slack_webhook").asText()).isEqualTo(replacementSlack);
        assertThat(replaced.getBody().at("/data/slack_webhook_unreadable").asBoolean()).isFalse();
        assertThat(replaced.getBody().at("/data/webhook_url").isNull()).isTrue();
        assertThat(owner.queryForObject(
                "SELECT webhook_url FROM notification_settings WHERE user_id = ?", String.class, user.id()))
                .isNull();

        String storedSlackAfterReplace = owner.queryForObject(
                "SELECT slack_webhook FROM notification_settings WHERE user_id = ?", String.class, user.id());
        assertThat(storedSlackAfterReplace).startsWith("enc:v1:k1:").doesNotContain("freshReplacement");
        assertThat(secretCipher.decrypt(storedSlackAfterReplace,
                SecretAad.notificationSettings(user.id(), NotificationSettingsSecrets.COLUMN_SLACK_WEBHOOK)))
                .isEqualTo(replacementSlack);
    }

    /* ── Helpers ────────────────────────────────────────────── */

    private TenantScope newProject() {
        long workspaceId = tenants.workspace();
        workspaces.add(workspaceId);
        TenantScope project = tenants.project(workspaceId);
        projectIds.add(project.projectId());
        return project;
    }

    private String rawSourceConfig(long sourceId) {
        return owner.queryForObject("SELECT config::text FROM log_sources WHERE id = ?", String.class, sourceId);
    }

    private LogSourceService serviceWithResolveHook(Runnable hook) {
        SshTargetPolicy hookedPolicy = new SshTargetPolicy(collectorProperties, hostSourcePermissions, host -> {
            hook.run();
            return InetAddress.getAllByName(host);
        });
        return new LogSourceService(
                logSourceRepository, orchestrator, logSourceMapper, localFilePathPolicy, hookedPolicy,
                transactionManager, projectLiveness, hostSourcePermissions, sourceQuota);
    }

    private static Map<String, String> sshConfigMap(
            String host, String password, String privateKey, String passphrase, String logFilePath) {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("host", host);
        map.put("port", "22");
        map.put("username", "deploy");
        if (password != null) {
            map.put("password", password);
        }
        if (privateKey != null) {
            map.put("privateKey", privateKey);
        }
        if (passphrase != null) {
            map.put("passphrase", passphrase);
        }
        map.put("hostKeyFingerprint", FP_A);
        map.put("mode", "file");
        map.put("logFilePath", logFilePath);
        return map;
    }

    private static JsonNode findById(JsonNode array, long id) {
        for (JsonNode node : array) {
            if (node.at("/id").asLong() == id) {
                return node;
            }
        }
        return null;
    }
}
