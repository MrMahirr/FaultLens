package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;

import com.faultlens.analyzer.engine.AnalysisResult;
import com.faultlens.analyzer.engine.RuleBasedEngine;
import com.faultlens.api.it.TenantFixture.ProjectData;
import com.faultlens.api.it.TenantFixture.User;
import com.faultlens.api.security.JwtService;
import com.faultlens.common.tenant.TenantScope;
import com.zaxxer.hikari.HikariDataSource;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;

/**
 * Integration tests for P11 / 23 manual analysis hardening:
 * <ul>
 *   <li>No database transaction or HikariCP pool connection is held while an analysis engine runs;</li>
 *   <li>If the log group is deleted while the engine is running, the call answers 404 like an
 *       unknown group and persists nothing;</li>
 *   <li>Manual trigger is limited to 30 calls per project and hour ({@code 429 RATE_LIMITED} with
 *       {@code Retry-After}).</li>
 * </ul>
 */
class ManualAnalysisIT extends AbstractIntegrationTest {

    @Autowired
    private JwtService jwt;
    @Autowired
    private DataSource dataSource;
    @Autowired
    @Qualifier("faultLensHikariDataSource")
    private HikariDataSource hikariDataSource;
    @Autowired
    private StringRedisTemplate redis;
    @MockitoSpyBean
    private RuleBasedEngine ruleBasedEngine;

    private final JdbcTemplate owner = ownerJdbc();
    private TenantFixture tenants;
    private TenantScope project;
    private ProjectData data;
    private User editor;

    @BeforeEach
    void setUp() {
        reset(ruleBasedEngine);
        tenants = new TenantFixture(owner, jwt);
        long workspace = tenants.workspace();
        project = tenants.project(workspace);
        editor = tenants.projectMember(project, "EDITOR");
        data = tenants.seedProjectData(project, editor.id(), editor.username());
    }

    @AfterEach
    void tearDown() {
        reset(ruleBasedEngine);
        Set<String> keys = redis.keys("faultlens:analysis-trigger-rate:*");
        if (keys != null && !keys.isEmpty()) {
            redis.delete(keys);
        }
        tenants.cleanUp();
    }

    @Test
    void slowEngineCallHoldsNoPoolConnectionAndStillPersistsResult() {
        AtomicBoolean txActiveDuringEngine = new AtomicBoolean(true);
        AtomicBoolean resourceBoundDuringEngine = new AtomicBoolean(true);
        AtomicInteger minActiveConnectionsDuringEngine = new AtomicInteger(Integer.MAX_VALUE);

        doAnswer(inv -> {
            txActiveDuringEngine.set(TransactionSynchronizationManager.isActualTransactionActive());
            resourceBoundDuringEngine.set(TransactionSynchronizationManager.hasResource(dataSource));
            for (int i = 0; i < 5; i++) {
                int active = hikariDataSource.getHikariPoolMXBean().getActiveConnections();
                minActiveConnectionsDuringEngine.accumulateAndGet(active, Math::min);
                Thread.sleep(40);
            }
            return new AnalysisResult("Slow Stub Cause", "Slow Stub Fix", null, 0.75, "AI");
        }).when(ruleBasedEngine).analyze(any(), any());

        ResponseEntity<JsonNode> resp = exchangeInProject(
                project.projectId(), HttpMethod.POST, "/api/v1/analyses/trigger/" + data.group(),
                editor.token(), null);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resp.getBody().at("/data/root_cause").asText()).isEqualTo("Slow Stub Cause");
        assertThat(resp.getBody().at("/data/engine_type").asText()).isEqualTo("AI");
        assertThat(txActiveDuringEngine.get()).as("no transaction active during engine call").isFalse();
        assertThat(resourceBoundDuringEngine.get()).as("no datasource connection bound during engine call").isFalse();
        assertThat(minActiveConnectionsDuringEngine.get())
                .as("no HikariCP pool connection held during slow engine call")
                .isZero();

        long storedId = resp.getBody().at("/data/id").asLong();
        Integer storedCount = owner.queryForObject(
                "SELECT count(*) FROM analyses WHERE id = ? AND project_id = ? AND root_cause = 'Slow Stub Cause'",
                Integer.class, storedId, project.projectId());
        assertThat(storedCount).isEqualTo(1);

        // Post-commit Kafka event (log-analysis -> AnalysisEventListener -> AlarmDispatcherService) still fires.
        await().atMost(Duration.ofSeconds(30)).until(() -> owner.queryForObject(
                "SELECT count(*) FROM alarms WHERE project_id = ? AND rule_id = 'AI_ANALYSIS' "
                        + "AND message LIKE '%Slow Stub Cause%'",
                Integer.class, project.projectId()) >= 1);
    }

    @Test
    void groupDeletedDuringSlowEngineCallAnswers404AndStoresNothing() {
        long ephemeralGroupId = owner.queryForObject(
                "INSERT INTO log_groups (workspace_id, project_id, fingerprint, first_message, severity, count, "
                        + "source_id, first_seen_at, last_seen_at) VALUES (?, ?, ?, 'ephemeral', 'ERROR', 1, ?, now(), now()) "
                        + "RETURNING id",
                Long.class, project.workspaceId(), project.projectId(),
                "ephemeral-" + UUID.randomUUID(), data.source());

        doAnswer(inv -> {
            owner.update("DELETE FROM log_groups WHERE id = ?", ephemeralGroupId);
            return new AnalysisResult("Too Late", "Ignored", null, 0.9, "AI");
        }).when(ruleBasedEngine).analyze(any(), any());

        ResponseEntity<JsonNode> resp = exchangeInProject(
                project.projectId(), HttpMethod.POST, "/api/v1/analyses/trigger/" + ephemeralGroupId,
                editor.token(), null);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(resp.getBody().at("/error/code").asText()).isEqualTo("RESOURCE_NOT_FOUND");
        Integer storedForDeleted = owner.queryForObject(
                "SELECT count(*) FROM analyses WHERE log_group_id = ?", Integer.class, ephemeralGroupId);
        assertThat(storedForDeleted).isZero();
    }

    @Test
    void thirtyFirstManualTriggerInOneProjectAnswers429WithRetryAfter() {
        for (int i = 0; i < 30; i++) {
            ResponseEntity<JsonNode> resp = exchangeInProject(
                    project.projectId(), HttpMethod.POST, "/api/v1/analyses/trigger/" + data.group(),
                    editor.token(), null);
            assertThat(resp.getStatusCode()).as("trigger %d", i + 1).isEqualTo(HttpStatus.OK);
        }

        ResponseEntity<JsonNode> thirtyFirst = exchangeInProject(
                project.projectId(), HttpMethod.POST, "/api/v1/analyses/trigger/" + data.group(),
                editor.token(), null);
        assertThat(thirtyFirst.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(thirtyFirst.getBody().at("/error/code").asText()).isEqualTo("RATE_LIMITED");
        assertThat(thirtyFirst.getHeaders().getFirst("Retry-After")).isNotBlank();
    }
}
