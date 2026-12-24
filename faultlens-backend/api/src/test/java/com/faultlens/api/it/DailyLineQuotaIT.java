package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.faultlens.api.it.TenantFixture.User;
import com.faultlens.api.quota.QuotaService;
import com.faultlens.api.quota.RedisDailyLineQuota;
import com.faultlens.api.security.JwtService;
import com.faultlens.common.tenant.DailyLineQuota;
import com.faultlens.common.tenant.DailyLineQuota.Reservation;
import com.faultlens.common.tenant.TenantScope;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

/**
 * The daily line quota (P11 / 22): the lines of a workspace are counted per UTC day in Redis; a push over
 * the limit is {@code 429 QUOTA_EXCEEDED} as a whole. Limits are set with the owner connection and put back
 * after each test.
 */
class DailyLineQuotaIT extends AbstractIntegrationTest {
    private static final List<String> LIMIT_COLUMNS = List.of("quota_personal_daily_lines", "quota_company_daily_lines");

    @Autowired
    private JwtService jwt;
    @Autowired
    private QuotaService limits;
    @Autowired
    private DailyLineQuota quota;
    @Autowired
    private StringRedisTemplate redis;

    private final JdbcTemplate owner = ownerJdbc();
    private final List<Long> workspaces = new ArrayList<>();
    private final List<Long> granted = new ArrayList<>();
    private Map<String, Object> savedLimits;
    private TenantFixture tenants;

    private record Space(long workspace, long projectId, User owner, String key) {
    }

    @BeforeEach
    void setUp() {
        tenants = new TenantFixture(owner, jwt);
        savedLimits = owner.queryForMap("SELECT " + String.join(", ", LIMIT_COLUMNS)
                + " FROM system_settings ORDER BY id LIMIT 1");
    }

    @AfterEach
    void cleanUp() {
        for (String column : LIMIT_COLUMNS) {
            owner.update("UPDATE system_settings SET " + column + " = ?", savedLimits.get(column));
        }
        granted.forEach(id -> owner.update("DELETE FROM platform_owners WHERE user_id = ?", id));
        tenants.cleanUp();
        for (Long id : workspaces) {
            // The pipeline stores what was accepted, a moment later: children before their sources, until it is done.
            await().atMost(Duration.ofSeconds(20)).ignoreExceptions().untilAsserted(() -> {
                for (int i = TenantFixture.PROJECT_TABLES.size() - 1; i >= 0; i--) {
                    owner.update("DELETE FROM " + TenantFixture.PROJECT_TABLES.get(i) + " WHERE workspace_id = ?", id);
                }
                assertThat(owner.update("DELETE FROM workspaces WHERE id = ?", id)).isEqualTo(1);
            });
            redis.delete(redis.keys("faultlens:quota-lines:" + id + ":*"));
        }
    }

    @Test
    void aRequestOverTheLimitIsRefusedAsAWholeAndCountsNothingButASmallerOneFits() {
        limit(10);
        Space space = space();

        assertThat(push(space, 8).getStatusCode().value()).isEqualTo(202);
        ResponseEntity<JsonNode> refused = push(space, 3);

        assertThat(refused.getStatusCode().value()).isEqualTo(429);
        assertThat(refused.getBody().at("/error/code").asText()).isEqualTo("QUOTA_EXCEEDED");
        long retryAfter = Long.parseLong(refused.getHeaders().getFirst("Retry-After"));
        assertThat(retryAfter).isBetween(1L, 86_400L);
        assertThat(quota.used(space.workspace).orElseThrow()).isEqualTo(8);
        assertThat(push(space, 2).getStatusCode().value()).isEqualTo(202);
        assertThat(push(space, 1).getStatusCode().value()).isEqualTo(429);
        assertThat(quota.used(space.workspace).orElseThrow()).isEqualTo(10);
        assertThat(quota.exhausted(Set.of(space.workspace))).containsExactly(space.workspace);
    }

    @Test
    void anotherWorkspaceIsUnaffected() {
        limit(3);
        Space full = space();
        Space other = space();

        assertThat(push(full, 3).getStatusCode().value()).isEqualTo(202);
        assertThat(push(full, 1).getStatusCode().value()).isEqualTo(429);

        assertThat(push(other, 3).getStatusCode().value()).isEqualTo(202);
        assertThat(quota.exhausted(Set.of(full.workspace, other.workspace)))
                .containsExactlyInAnyOrder(full.workspace, other.workspace);
        assertThat(quota.used(other.workspace).orElseThrow()).isEqualTo(3);
    }

    @Test
    void aSuperOwnersWorkspaceIsNeverRefusedButCounted() {
        limit(2);
        Space space = space();
        owner.update("INSERT INTO platform_owners (user_id) VALUES (?)", space.owner.id());
        granted.add(space.owner.id());
        assertThat(limits.limitsOf(space.workspace)).isEmpty();

        assertThat(push(space, 5).getStatusCode().value()).isEqualTo(202);
        assertThat(push(space, 5).getStatusCode().value()).isEqualTo(202);

        assertThat(quota.used(space.workspace).orElseThrow()).isEqualTo(10);
        assertThat(quota.exhausted(Set.of(space.workspace))).isEmpty();
    }

    @Test
    void parallelRequestsNeverPassTheLimit() throws Exception {
        limit(10);
        Space space = space();
        int requests = 8;
        ExecutorService pool = Executors.newFixedThreadPool(requests);
        CyclicBarrier start = new CyclicBarrier(requests);
        try {
            List<Future<Integer>> answers = new ArrayList<>();
            for (int i = 0; i < requests; i++) {
                answers.add(pool.submit(() -> {
                    start.await();
                    return push(space, 3).getStatusCode().value();
                }));
            }
            long accepted = 0;
            for (Future<Integer> answer : answers) {
                accepted += answer.get() == 202 ? 1 : 0;
            }
            assertThat(accepted).isEqualTo(3);
        } finally {
            pool.shutdownNow();
        }
        assertThat(quota.used(space.workspace).orElseThrow()).isEqualTo(9);
    }

    @Test
    void aNewUtcDayStartsEmptyAndARefusalCountsNothing() {
        limit(5);
        long workspace = tenants.workspace();
        workspaces.add(workspace);
        Instant today = Instant.parse("2026-06-01T12:00:00Z");
        RedisDailyLineQuota first = new RedisDailyLineQuota(redis, limits, Clock.fixed(today, ZoneOffset.UTC));
        RedisDailyLineQuota next = new RedisDailyLineQuota(redis, limits,
                Clock.fixed(today.plus(Duration.ofDays(1)), ZoneOffset.UTC));

        Reservation reserved = first.reserve(workspace, 5);
        assertThat(reserved.accepted()).isTrue();
        assertThat(reserved.retryAfterSeconds()).isEqualTo(12 * 3600);
        assertThat(first.reserve(workspace, 1).accepted()).isFalse();
        assertThat(first.exhausted(Set.of(workspace))).containsExactly(workspace);

        assertThat(next.used(workspace).orElseThrow()).isZero();
        assertThat(next.exhausted(Set.of(workspace))).isEmpty();
        assertThat(next.reserve(workspace, 5).accepted()).isTrue();

        // Given back on the day it was counted on, not on today's.
        first.release(reserved);
        assertThat(first.used(workspace).orElseThrow()).isZero();
        assertThat(next.used(workspace).orElseThrow()).isEqualTo(5);
        first.release(reserved); // never below 0
        assertThat(first.used(workspace).orElseThrow()).isZero();
        assertThat(redis.getExpire("faultlens:quota-lines:" + workspace + ":2026-06-01")).isPositive();
    }

    @Test
    void aSingleLargeRecordIsRefusedWith429WhenTooFewLinesRemain() {
        limit(5);
        Space space = space();

        assertThat(push(space, 3).getStatusCode().value()).isEqualTo(202);
        // 9000 bytes + labels (~20 bytes) = 3 quota lines, but only 2 remain.
        ResponseEntity<JsonNode> refused = pushRecords(space, List.of(
                Map.of("message", "x".repeat(9_000), "severity", "INFO")));

        assertThat(refused.getStatusCode().value()).isEqualTo(429);
        assertThat(refused.getBody().at("/error/code").asText()).isEqualTo("QUOTA_EXCEEDED");
        long retryAfter = Long.parseLong(refused.getHeaders().getFirst("Retry-After"));
        assertThat(retryAfter).isBetween(1L, 86_400L);
        assertThat(quota.used(space.workspace).orElseThrow()).isEqualTo(3);

        // A single 2-line record (5000 bytes + labels) fits in the remaining 2 lines and reports 1 record accepted.
        ResponseEntity<JsonNode> accepted = pushRecords(space, List.of(
                Map.of("message", "x".repeat(5_000), "severity", "INFO")));
        assertThat(accepted.getStatusCode().value()).isEqualTo(202);
        assertThat(accepted.getBody().at("/data/accepted").asInt()).isEqualTo(1);
        assertThat(quota.used(space.workspace).orElseThrow()).isEqualTo(5);
        assertThat(quota.exhausted(Set.of(space.workspace))).containsExactly(space.workspace);
    }

    @Test
    void linesAlreadyDeliveredAreAddedWithoutRefusalAndExhaustTheWorkspace() {
        limit(5);
        long workspace = tenants.workspace();
        workspaces.add(workspace);

        quota.add(workspace, java.time.LocalDate.now(ZoneOffset.UTC), 4);
        assertThat(quota.exhausted(Set.of(workspace))).isEmpty();
        quota.add(workspace, java.time.LocalDate.now(ZoneOffset.UTC), 9);

        assertThat(quota.used(workspace).orElseThrow()).isEqualTo(13);
        assertThat(quota.exhausted(Set.of(workspace))).containsExactly(workspace);
        assertThat(quota.reserve(workspace, 1).accepted()).isFalse();
    }

    /* ── Helpers ────────────────────────────────────────────── */

    private void limit(long lines) {
        owner.update("UPDATE system_settings SET quota_company_daily_lines = ?, quota_personal_daily_lines = ?",
                lines, lines);
    }

    /** A company workspace with an owner, a project, an HTTP source and an API key for it. */
    private Space space() {
        long id = tenants.workspace();
        workspaces.add(id);
        User workspaceOwner = tenants.workspaceMember(id, "OWNER");
        TenantScope project = tenants.project(id);
        ResponseEntity<JsonNode> source = exchangeInProject(project.projectId(), HttpMethod.POST, "/api/v1/sources",
                workspaceOwner.token(), Map.of("name", "lines-" + UUID.randomUUID(), "type", "HTTP", "config", "{}",
                        "enabled", true));
        assertThat(source.getStatusCode().value()).as("source: " + source.getBody()).isEqualTo(201);
        ResponseEntity<JsonNode> key = exchangeInProject(project.projectId(), HttpMethod.POST, "/api/v1/api-keys",
                workspaceOwner.token(), Map.of("name", "lines-it", "scopes", List.of("logs:ingest"),
                        "source_id", source.getBody().at("/data/id").asLong()));
        assertThat(key.getStatusCode().value()).as("key: " + key.getBody()).isEqualTo(201);
        return new Space(id, project.projectId(), workspaceOwner, key.getBody().at("/data/token").asText());
    }

    private ResponseEntity<JsonNode> push(Space space, int lines) {
        List<Map<String, Object>> records = new ArrayList<>();
        for (int i = 0; i < lines; i++) {
            records.add(Map.of("message", "quota line " + i, "severity", "INFO"));
        }
        return pushRecords(space, records);
    }

    private ResponseEntity<JsonNode> pushRecords(Space space, List<Map<String, Object>> records) {
        return exchangeWithProjectHeader(null, HttpMethod.POST, "/api/v1/ingest/logs", space.key, records);
    }
}
