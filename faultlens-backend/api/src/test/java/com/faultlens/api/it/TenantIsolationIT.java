package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.faultlens.api.it.LiveSocketClient.LiveSocket;
import com.faultlens.api.it.TenantFixture.Invited;
import com.faultlens.api.it.TenantFixture.ProjectData;
import com.faultlens.api.it.TenantFixture.User;
import com.faultlens.api.security.JwtService;
import com.faultlens.api.service.InAppNotificationService;
import com.faultlens.collector.kafka.LogEventProducer;
import com.faultlens.collector.service.CollectorOrchestrator;
import com.faultlens.common.dto.LogEventDto;
import com.faultlens.common.enums.Severity;
import com.faultlens.common.tenant.TenantScope;
import io.opentelemetry.proto.collector.logs.v1.ExportLogsServiceRequest;
import io.opentelemetry.proto.common.v1.AnyValue;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.logs.v1.LogRecord;
import io.opentelemetry.proto.logs.v1.ResourceLogs;
import io.opentelemetry.proto.logs.v1.ScopeLogs;
import io.opentelemetry.proto.logs.v1.SeverityNumber;
import io.opentelemetry.proto.resource.v1.Resource;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.JsonNode;

/**
 * P11 / 9 — tenant leak test suite.
 *
 * <p>Discovers every application HTTP endpoint from {@link RequestMappingHandlerMapping} at runtime
 * so any new controller method fails the build until classified and covered here. Seeds two
 * independent workspaces A and B with every project-scoped resource, memberships and user
 * notification preferences, then proves a member of A cannot read, mutate or infer anything in B
 * through HTTP, API keys, WebSockets or the Redis statistics cache.
 */
class TenantIsolationIT extends AbstractIntegrationTest {
    private static final long UNKNOWN_ID = 999_999_999_999L;
    private static final ProjectData UNKNOWN_DATA = new ProjectData(
            new TenantScope(UNKNOWN_ID, UNKNOWN_ID, false), "unknown", UNKNOWN_ID, UNKNOWN_ID, UNKNOWN_ID, UNKNOWN_ID,
            UNKNOWN_ID, UNKNOWN_ID, UNKNOWN_ID, UNKNOWN_ID, UNKNOWN_ID, UNKNOWN_ID, UNKNOWN_ID);
    /** Names of the workspaces the matrix creates through the API; removed after each test. */
    private static final String CREATED_PREFIX = "iso-created-";
    /** Usernames of the staff accounts the matrix creates in A; removed after each test. */
    private static final String STAFF_PREFIX = "iso-staff-";
    private static final Duration TIMEOUT = Duration.ofSeconds(60);

    /** Every discovered application endpoint must fall into one of these isolation contracts. */
    enum EndpointKind {
        /** GET of one project-scoped resource (or sub-resource) by id: B's id answers 404 like an unknown id. */
        PROJECT_SINGLE_READ,
        /** GET list or project stats: answers 200 containing nothing of B; B's header answers 404. */
        PROJECT_LIST_OR_STATS,
        /** Write/delete/action on one project-scoped resource by id: B's id answers 404 and leaves B untouched. */
        PROJECT_SINGLE_WRITE,
        /** Collection-level project write/clear: foreign ids are rejected or ignored and never touch B. */
        PROJECT_SCOPED_WRITE,
        /** Ingest endpoints take API keys only: user tokens are refused with 403 regardless of project header. */
        API_KEY_INGEST,
        /**
         * Manages a workspace or project by its id, on a path without a project: B's ids answer 404 like
         * unknown ids whatever header is sent, and B's rows stay as they were. Own ids prove that the
         * endpoint is reached (and that a member without management rights is refused).
         */
        WORKSPACE_MANAGEMENT,
        /** Platform-admin endpoints: a workspace OWNER without platform ADMIN is refused with 403. */
        GLOBAL_ADMIN,
        /** Authenticated global read-only endpoint: exposes no tenant-specific data. */
        GLOBAL_AUTHENTICATED,
        /** Bound to CurrentUser.id() only: never returns or modifies B's account or notification settings. */
        SELF_ACCOUNT,
        /** Unauthenticated auth lifecycle endpoints: never leak or mutate B. */
        PUBLIC_AUTH
    }

    /** Stable runtime identifier of one HTTP endpoint from RequestMappingHandlerMapping. */
    record EndpointKey(HttpMethod method, String pattern) implements Comparable<EndpointKey> {
        @Override
        public int compareTo(EndpointKey other) {
            int byPath = pattern.compareTo(other.pattern);
            return byPath != 0 ? byPath : method.name().compareTo(other.method.name());
        }

        @Override
        public String toString() {
            return method + " " + pattern;
        }
    }

    /** Fixture bundle passed to each endpoint's path/body resolver. */
    private record Fixtures(ProjectData own, ProjectData foreign, User ownerA, User editorA, User ownerB, User editorB,
                            String foreignWebhookMarker, long foreignExtraEntryId,
                            long foreignExtraActiveAlarmId, long foreignExtraAcknowledgedAlarmId,
                            Invited foreignInvitation) {
        List<Long> allForeignLogEntryIds() {
            return List.of(foreign.entry(), foreign.neighbour(), foreignExtraEntryId);
        }

        List<Long> allForeignAlarmIds() {
            return List.of(foreign.alarm(), foreignExtraActiveAlarmId, foreignExtraAcknowledgedAlarmId);
        }
    }

    /** Data-driven specification of how to probe a classified endpoint against tenant B and positive-control A. */
    private record EndpointSpec(EndpointKind kind,
                                Function<ProjectData, String> itemPath,
                                Function<Fixtures, String> foreignPath,
                                Function<Fixtures, Object> body,
                                HttpStatus expectedStatusInOwnProject,
                                String expectedOwnErrorCode,
                                BiConsumer<TenantIsolationIT, JsonNode> listOrStatsCheck) {
        static EndpointSpec singleRead(Function<ProjectData, String> itemPath) {
            return new EndpointSpec(EndpointKind.PROJECT_SINGLE_READ, itemPath,
                    f -> itemPath.apply(f.foreign()), f -> null, HttpStatus.OK, null, null);
        }

        static EndpointSpec listOrStats(String path, BiConsumer<TenantIsolationIT, JsonNode> check) {
            return new EndpointSpec(EndpointKind.PROJECT_LIST_OR_STATS, null, f -> path, f -> null,
                    HttpStatus.OK, null, check);
        }

        static EndpointSpec itemList(Function<ProjectData, String> itemPath,
                                     BiConsumer<TenantIsolationIT, JsonNode> check) {
            return new EndpointSpec(EndpointKind.PROJECT_LIST_OR_STATS, itemPath,
                    f -> itemPath.apply(f.foreign()), f -> null, HttpStatus.OK, null, check);
        }

        static EndpointSpec singleWrite(Function<ProjectData, String> itemPath, Function<Fixtures, Object> body,
                                        HttpStatus expectedOwnStatus) {
            return new EndpointSpec(EndpointKind.PROJECT_SINGLE_WRITE, itemPath,
                    f -> itemPath.apply(f.foreign()), body, expectedOwnStatus, null, null);
        }

        static EndpointSpec singleWrite(Function<ProjectData, String> itemPath, Function<Fixtures, Object> body,
                                        HttpStatus expectedOwnStatus, String expectedOwnErrorCode) {
            return new EndpointSpec(EndpointKind.PROJECT_SINGLE_WRITE, itemPath,
                    f -> itemPath.apply(f.foreign()), body, expectedOwnStatus, expectedOwnErrorCode, null);
        }

        static EndpointSpec scopedWrite(Function<Fixtures, String> path, Function<Fixtures, Object> body,
                                        HttpStatus expectedStatus) {
            return new EndpointSpec(EndpointKind.PROJECT_SCOPED_WRITE, null, path, body, expectedStatus, null, null);
        }

        static EndpointSpec apiKeyIngest(String path, Function<Fixtures, Object> body) {
            return new EndpointSpec(EndpointKind.API_KEY_INGEST, null, f -> path, body, HttpStatus.FORBIDDEN, null, null);
        }

        static EndpointSpec management(Function<ProjectData, String> itemPath, Function<Fixtures, Object> body,
                                       BiConsumer<TenantIsolationIT, JsonNode> ownIdsControl) {
            return new EndpointSpec(EndpointKind.WORKSPACE_MANAGEMENT, itemPath,
                    f -> itemPath.apply(f.foreign()), body, HttpStatus.NOT_FOUND, null, ownIdsControl);
        }

        /**
         * Management of one member of a workspace ({@code /workspaces/{id}/members/{userId}...}): the
         * foreign path names B's workspace and a member of B, the unknown one an unknown workspace and user.
         */
        static EndpointSpec memberManagement(java.util.function.BiFunction<ProjectData, Long, String> memberPath,
                                             Function<Fixtures, Object> body,
                                             BiConsumer<TenantIsolationIT, JsonNode> ownIdsControl) {
            return new EndpointSpec(EndpointKind.WORKSPACE_MANAGEMENT, d -> memberPath.apply(d, UNKNOWN_ID),
                    f -> memberPath.apply(f.foreign(), f.editorB().id()), body, HttpStatus.NOT_FOUND, null, ownIdsControl);
        }

        /** As {@link #memberManagement}, for one invitation: the foreign path names B's open invitation. */
        static EndpointSpec invitationManagement(java.util.function.BiFunction<ProjectData, Long, String> invitationPath,
                                                 BiConsumer<TenantIsolationIT, JsonNode> ownIdsControl) {
            return new EndpointSpec(EndpointKind.WORKSPACE_MANAGEMENT, d -> invitationPath.apply(d, UNKNOWN_ID),
                    f -> invitationPath.apply(f.foreign(), f.foreignInvitation().id()), f -> null, HttpStatus.NOT_FOUND,
                    null, ownIdsControl);
        }

        static EndpointSpec globalAdmin(Function<Fixtures, String> path, Function<Fixtures, Object> body) {
            return new EndpointSpec(EndpointKind.GLOBAL_ADMIN, null, path, body, HttpStatus.FORBIDDEN, null, null);
        }

        static EndpointSpec globalAuthenticated(String path) {
            return new EndpointSpec(EndpointKind.GLOBAL_AUTHENTICATED, null, f -> path, f -> null, HttpStatus.OK, null, null);
        }

        static EndpointSpec selfAccount(String path, Function<Fixtures, Object> body, HttpStatus expectedStatus) {
            return new EndpointSpec(EndpointKind.SELF_ACCOUNT, null, f -> path, body, expectedStatus, null, null);
        }

        static EndpointSpec selfAccount(String path, Function<Fixtures, Object> body, HttpStatus expectedStatus,
                                        BiConsumer<TenantIsolationIT, JsonNode> check) {
            return new EndpointSpec(EndpointKind.SELF_ACCOUNT, null, f -> path, body, expectedStatus, null, check);
        }

        static EndpointSpec publicAuth(String path, Function<Fixtures, Object> body, HttpStatus expectedStatus) {
            return new EndpointSpec(EndpointKind.PUBLIC_AUTH, null, f -> path, body, expectedStatus, null, null);
        }
    }

    /** Complete classification of every application endpoint. A new endpoint fails until added here. */
    private static final Map<EndpointKey, EndpointSpec> ENDPOINTS = buildEndpointTable();

    private static Map<EndpointKey, EndpointSpec> buildEndpointTable() {
        Map<EndpointKey, EndpointSpec> table = new LinkedHashMap<>();

        // Alarms
        put(table, HttpMethod.GET, "/api/v1/alarms", EndpointSpec.listOrStats("/api/v1/alarms",
                (it, body) -> it.assertPagedIds("GET /api/v1/alarms", body,
                        List.of(it.fixtures.own().alarm()), it.fixtures.allForeignAlarmIds(),
                        it.fixtures.own().marker())));
        put(table, HttpMethod.GET, "/api/v1/alarms/stats", EndpointSpec.listOrStats("/api/v1/alarms/stats",
                TenantIsolationIT::assertAlarmStatsIsolated));
        put(table, HttpMethod.PUT, "/api/v1/alarms/{id}/ack", EndpointSpec.singleWrite(
                d -> "/api/v1/alarms/" + d.alarm() + "/ack", f -> null, HttpStatus.OK));
        put(table, HttpMethod.PUT, "/api/v1/alarms/{id}/resolve", EndpointSpec.singleWrite(
                d -> "/api/v1/alarms/" + d.alarm() + "/resolve", f -> null, HttpStatus.OK));
        put(table, HttpMethod.DELETE, "/api/v1/alarms/{id}", EndpointSpec.singleWrite(
                d -> "/api/v1/alarms/" + d.alarm(), f -> null, HttpStatus.NO_CONTENT));

        // Alarm rules
        put(table, HttpMethod.GET, "/api/v1/alarms/rules", EndpointSpec.listOrStats("/api/v1/alarms/rules",
                (it, body) -> it.assertArrayIds("GET /api/v1/alarms/rules", body,
                        List.of(it.fixtures.own().rule()), List.of(it.fixtures.foreign().rule()),
                        it.fixtures.own().marker())));
        put(table, HttpMethod.GET, "/api/v1/alarms/rules/{id}", EndpointSpec.singleRead(
                d -> "/api/v1/alarms/rules/" + d.rule()));
        put(table, HttpMethod.POST, "/api/v1/alarms/rules", EndpointSpec.scopedWrite(
                f -> "/api/v1/alarms/rules",
                f -> Map.of("name", "probe", "type", "NEW_GROUP", "severity", "ERROR",
                        "source_ids", List.of(f.foreign().source())),
                HttpStatus.NOT_FOUND));
        put(table, HttpMethod.PUT, "/api/v1/alarms/rules/{id}", EndpointSpec.singleWrite(
                d -> "/api/v1/alarms/rules/" + d.rule(),
                f -> Map.of("name", "probe-" + UUID.randomUUID(), "type", "NEW_GROUP", "severity", "ERROR"),
                HttpStatus.OK));
        put(table, HttpMethod.POST, "/api/v1/alarms/rules/{id}/enable", EndpointSpec.singleWrite(
                d -> "/api/v1/alarms/rules/" + d.rule() + "/enable", f -> null, HttpStatus.OK));
        put(table, HttpMethod.POST, "/api/v1/alarms/rules/{id}/disable", EndpointSpec.singleWrite(
                d -> "/api/v1/alarms/rules/" + d.rule() + "/disable", f -> null, HttpStatus.OK));
        put(table, HttpMethod.DELETE, "/api/v1/alarms/rules/{id}", EndpointSpec.singleWrite(
                d -> "/api/v1/alarms/rules/" + d.rule(), f -> null, HttpStatus.NO_CONTENT));

        // Analyses
        put(table, HttpMethod.GET, "/api/v1/analyses", EndpointSpec.listOrStats("/api/v1/analyses",
                (it, body) -> it.assertPagedIds("GET /api/v1/analyses", body,
                        List.of(it.fixtures.own().analysis()), List.of(it.fixtures.foreign().analysis()),
                        it.fixtures.own().marker())));
        put(table, HttpMethod.DELETE, "/api/v1/analyses", EndpointSpec.scopedWrite(
                f -> "/api/v1/analyses?sourceId=" + f.foreign().source(), f -> null, HttpStatus.OK));
        put(table, HttpMethod.GET, "/api/v1/analyses/{id}", EndpointSpec.singleRead(
                d -> "/api/v1/analyses/" + d.analysis()));
        put(table, HttpMethod.POST, "/api/v1/analyses/trigger/{groupId}", EndpointSpec.singleWrite(
                d -> "/api/v1/analyses/trigger/" + d.group(), f -> null, HttpStatus.OK));

        // API keys
        put(table, HttpMethod.GET, "/api/v1/api-keys", EndpointSpec.listOrStats("/api/v1/api-keys",
                (it, body) -> it.assertArrayIds("GET /api/v1/api-keys", body,
                        List.of(it.fixtures.own().key()), List.of(it.fixtures.foreign().key()),
                        it.fixtures.own().marker())));
        put(table, HttpMethod.POST, "/api/v1/api-keys", EndpointSpec.scopedWrite(
                f -> "/api/v1/api-keys",
                f -> Map.of("name", "probe", "scopes", List.of("logs:ingest"), "source_id", f.foreign().source()),
                HttpStatus.NOT_FOUND));
        put(table, HttpMethod.DELETE, "/api/v1/api-keys/{id}", EndpointSpec.singleWrite(
                d -> "/api/v1/api-keys/" + d.key(), f -> null, HttpStatus.NO_CONTENT));

        // Deployments
        put(table, HttpMethod.GET, "/api/v1/deployments", EndpointSpec.listOrStats("/api/v1/deployments",
                (it, body) -> it.assertPagedIds("GET /api/v1/deployments", body,
                        List.of(it.fixtures.own().deployment()), List.of(it.fixtures.foreign().deployment()),
                        it.fixtures.own().marker())));
        put(table, HttpMethod.POST, "/api/v1/deployments", EndpointSpec.scopedWrite(
                f -> "/api/v1/deployments",
                f -> Map.of("id", f.foreign().deployment(), "service_name", "probe-svc", "version", "2.0",
                        "environment", "PRODUCTION", "deployed_at", Instant.now().toString(),
                        "workspace_id", f.foreign().project().workspaceId(),
                        "project_id", f.foreign().project().projectId()),
                HttpStatus.OK));

        // Logs & log groups
        put(table, HttpMethod.GET, "/api/v1/logs", EndpointSpec.listOrStats("/api/v1/logs",
                (it, body) -> it.assertPagedIds("GET /api/v1/logs", body,
                        List.of(it.fixtures.own().entry(), it.fixtures.own().neighbour()),
                        it.fixtures.allForeignLogEntryIds(), it.fixtures.own().marker())));
        put(table, HttpMethod.GET, "/api/v1/logs/{id}", EndpointSpec.singleRead(
                d -> "/api/v1/logs/" + d.entry()));
        put(table, HttpMethod.GET, "/api/v1/logs/{id}/context", EndpointSpec.singleRead(
                d -> "/api/v1/logs/" + d.entry() + "/context"));
        put(table, HttpMethod.GET, "/api/v1/logs/groups", EndpointSpec.listOrStats("/api/v1/logs/groups",
                (it, body) -> it.assertPagedIds("GET /api/v1/logs/groups", body,
                        List.of(it.fixtures.own().group()), List.of(it.fixtures.foreign().group()),
                        it.fixtures.own().marker())));
        put(table, HttpMethod.GET, "/api/v1/logs/groups/{id}", EndpointSpec.singleRead(
                d -> "/api/v1/logs/groups/" + d.group()));
        put(table, HttpMethod.PATCH, "/api/v1/logs/groups/{id}", EndpointSpec.singleWrite(
                d -> "/api/v1/logs/groups/" + d.group(),
                f -> Map.of("status", "RESOLVED"), HttpStatus.OK));
        put(table, HttpMethod.PUT, "/api/v1/logs/groups/{id}/assignee", EndpointSpec.singleWrite(
                d -> "/api/v1/logs/groups/" + d.group() + "/assignee",
                f -> Map.of("assignee", f.ownerA().username()), HttpStatus.OK));
        put(table, HttpMethod.GET, "/api/v1/logs/groups/assignees", EndpointSpec.listOrStats(
                "/api/v1/logs/groups/assignees", TenantIsolationIT::assertAssigneesIsolated));
        put(table, HttpMethod.GET, "/api/v1/logs/groups/{id}/comments", EndpointSpec.singleRead(
                d -> "/api/v1/logs/groups/" + d.group() + "/comments"));
        put(table, HttpMethod.POST, "/api/v1/logs/groups/{id}/comments", EndpointSpec.singleWrite(
                d -> "/api/v1/logs/groups/" + d.group() + "/comments",
                f -> Map.of("body", "probe"), HttpStatus.CREATED));
        put(table, HttpMethod.PUT, "/api/v1/logs/groups/{id}/comments/{commentId}", EndpointSpec.singleWrite(
                d -> "/api/v1/logs/groups/" + d.group() + "/comments/" + d.comment(),
                f -> Map.of("body", "probe"), HttpStatus.OK));
        put(table, HttpMethod.DELETE, "/api/v1/logs/groups/{id}/comments/{commentId}", EndpointSpec.singleWrite(
                d -> "/api/v1/logs/groups/" + d.group() + "/comments/" + d.comment(),
                f -> null, HttpStatus.NO_CONTENT));
        put(table, HttpMethod.POST, "/api/v1/logs/groups/{id}/merge", EndpointSpec.singleWrite(
                d -> "/api/v1/logs/groups/" + d.group() + "/merge",
                f -> Map.of("target_id", f.own().group()), HttpStatus.OK));
        put(table, HttpMethod.POST, "/api/v1/logs/groups/{id}/unmerge", EndpointSpec.singleWrite(
                d -> "/api/v1/logs/groups/" + d.group() + "/unmerge",
                f -> null, HttpStatus.CONFLICT, "GROUP_NOT_MERGED"));
        put(table, HttpMethod.GET, "/api/v1/logs/groups/{id}/events", EndpointSpec.singleRead(
                d -> "/api/v1/logs/groups/" + d.group() + "/events"));
        // Lists entries for a group id: returns an empty page for unknown and foreign group ids alike.
        put(table, HttpMethod.GET, "/api/v1/logs/groups/{id}/entries", EndpointSpec.itemList(
                d -> "/api/v1/logs/groups/" + d.group() + "/entries",
                TenantIsolationIT::assertGroupEntriesIsolated));
        put(table, HttpMethod.GET, "/api/v1/logs/stats", EndpointSpec.listOrStats(
                "/api/v1/logs/stats?windowMinutes=60", TenantIsolationIT::assertLogStatsIsolated));
        put(table, HttpMethod.DELETE, "/api/v1/logs/clear", EndpointSpec.scopedWrite(
                f -> "/api/v1/logs/clear?sourceId=" + f.foreign().source(), f -> null, HttpStatus.OK));

        // Sources
        put(table, HttpMethod.GET, "/api/v1/sources", EndpointSpec.listOrStats("/api/v1/sources",
                (it, body) -> it.assertArrayIds("GET /api/v1/sources", body,
                        List.of(it.fixtures.own().source()), List.of(it.fixtures.foreign().source()),
                        it.fixtures.own().marker())));
        put(table, HttpMethod.POST, "/api/v1/sources", EndpointSpec.scopedWrite(
                f -> "/api/v1/sources",
                f -> Map.of("name", "probe-" + UUID.randomUUID(), "type", "HTTP", "config", "{}", "enabled", false,
                        "workspace_id", f.foreign().project().workspaceId(),
                        "project_id", f.foreign().project().projectId()),
                HttpStatus.CREATED));
        put(table, HttpMethod.PUT, "/api/v1/sources/{id}", EndpointSpec.singleWrite(
                d -> "/api/v1/sources/" + d.source(),
                f -> Map.of("name", "probe-" + UUID.randomUUID(), "type", "HTTP", "config", "{}", "enabled", false),
                HttpStatus.OK));
        put(table, HttpMethod.DELETE, "/api/v1/sources/{id}", EndpointSpec.singleWrite(
                d -> "/api/v1/sources/" + d.source(), f -> null, HttpStatus.NO_CONTENT));
        put(table, HttpMethod.POST, "/api/v1/sources/{id}/test", EndpointSpec.singleWrite(
                d -> "/api/v1/sources/" + d.source() + "/test", f -> null, HttpStatus.OK));
        put(table, HttpMethod.POST, "/api/v1/sources/test-config", EndpointSpec.scopedWrite(
                f -> "/api/v1/sources/test-config",
                f -> Map.of("name", "probe-cfg", "type", "HTTP", "config", "{}", "enabled", false),
                HttpStatus.OK));
        put(table, HttpMethod.POST, "/api/v1/sources/{id}/enable", EndpointSpec.singleWrite(
                d -> "/api/v1/sources/" + d.source() + "/enable", f -> null, HttpStatus.OK));
        put(table, HttpMethod.POST, "/api/v1/sources/{id}/disable", EndpointSpec.singleWrite(
                d -> "/api/v1/sources/" + d.source() + "/disable", f -> null, HttpStatus.OK));

        // API-key-only ingest
        put(table, HttpMethod.POST, "/api/v1/ingest/logs", EndpointSpec.apiKeyIngest(
                "/api/v1/ingest/logs", f -> List.of(Map.of("message", "user-token-probe"))));
        put(table, HttpMethod.POST, "/v1/logs", EndpointSpec.apiKeyIngest(
                "/v1/logs", f -> Map.of("resourceLogs", List.of())));

        // Platform-admin user & system settings endpoints (not accessible to a workspace-only OWNER)
        put(table, HttpMethod.GET, "/api/v1/platform/users", EndpointSpec.globalAdmin(
                f -> "/api/v1/platform/users", f -> null));
        put(table, HttpMethod.POST, "/api/v1/platform/users", EndpointSpec.globalAdmin(
                f -> "/api/v1/platform/users",
                f -> Map.of("username", "probe-" + UUID.randomUUID().toString().substring(0, 8),
                        "role", "VIEWER", "password", "initial-pass-1")));
        put(table, HttpMethod.PUT, "/api/v1/platform/users/{id}/role", EndpointSpec.globalAdmin(
                f -> "/api/v1/platform/users/" + f.ownerB().id() + "/role", f -> Map.of("role", "ADMIN")));
        put(table, HttpMethod.POST, "/api/v1/platform/users/{id}/reset-password", EndpointSpec.globalAdmin(
                f -> "/api/v1/platform/users/" + f.ownerB().id() + "/reset-password",
                f -> Map.of("password", "reset-pass-1")));
        put(table, HttpMethod.DELETE, "/api/v1/platform/users/{id}", EndpointSpec.globalAdmin(
                f -> "/api/v1/platform/users/" + f.ownerB().id(), f -> null));
        put(table, HttpMethod.GET, "/api/v1/platform/settings", EndpointSpec.globalAdmin(
                f -> "/api/v1/platform/settings", f -> null));
        put(table, HttpMethod.PUT, "/api/v1/platform/settings", EndpointSpec.globalAdmin(
                f -> "/api/v1/platform/settings",
                f -> Map.of("log_retention_days", 30, "default_engine", "rule", "language", "tr")));

        // Global authenticated read
        put(table, HttpMethod.GET, "/api/v1/settings/language", EndpointSpec.globalAuthenticated("/api/v1/settings/language"));

        // Workspace and project management (P11 / 11, 23): by id, without a project header
        put(table, HttpMethod.PATCH, "/api/v1/workspaces/{id}", EndpointSpec.management(
                d -> "/api/v1/workspaces/" + d.project().workspaceId(),
                f -> Map.of("name", "hijack-" + UUID.randomUUID()),
                TenantIsolationIT::assertOwnWorkspaceManagement));
        put(table, HttpMethod.DELETE, "/api/v1/workspaces/{id}", EndpointSpec.management(
                d -> "/api/v1/workspaces/" + d.project().workspaceId() + "?confirm_name=" + d.marker(),
                f -> null,
                TenantIsolationIT::assertOwnWorkspaceDeletion));
        put(table, HttpMethod.POST, "/api/v1/workspaces/{id}/restore", EndpointSpec.management(
                d -> "/api/v1/workspaces/" + d.project().workspaceId() + "/restore",
                f -> null,
                TenantIsolationIT::assertOwnWorkspaceRestore));
        put(table, HttpMethod.POST, "/api/v1/workspaces/{id}/convert-to-company", EndpointSpec.management(
                d -> "/api/v1/workspaces/" + d.project().workspaceId() + "/convert-to-company",
                f -> null,
                TenantIsolationIT::assertOwnConversionToCompany));
        put(table, HttpMethod.POST, "/api/v1/workspaces/{id}/projects", EndpointSpec.management(
                d -> "/api/v1/workspaces/" + d.project().workspaceId() + "/projects",
                f -> Map.of("name", "hijack-" + UUID.randomUUID()),
                TenantIsolationIT::assertOwnProjectCreation));
        put(table, HttpMethod.PATCH, "/api/v1/projects/{id}", EndpointSpec.management(
                d -> "/api/v1/projects/" + d.project().projectId(),
                f -> Map.of("name", "hijack-" + UUID.randomUUID()),
                TenantIsolationIT::assertOwnProjectRename));
        put(table, HttpMethod.DELETE, "/api/v1/projects/{id}", EndpointSpec.management(
                d -> "/api/v1/projects/" + d.project().projectId() + "?confirm_name=" + d.marker(),
                f -> null,
                TenantIsolationIT::assertOwnProjectDeletion));

        // Usage against the limits (P11 / 22): by id, for owners and admins.
        put(table, HttpMethod.GET, "/api/v1/workspaces/{id}/usage", EndpointSpec.management(
                d -> "/api/v1/workspaces/" + d.project().workspaceId() + "/usage",
                f -> null,
                TenantIsolationIT::assertOwnUsage));

        // Workspace members and staff accounts (P11 / 18): by id, without a project header
        put(table, HttpMethod.GET, "/api/v1/workspaces/{id}/members", EndpointSpec.management(
                d -> "/api/v1/workspaces/" + d.project().workspaceId() + "/members",
                f -> null,
                TenantIsolationIT::assertOwnMemberList));
        put(table, HttpMethod.POST, "/api/v1/workspaces/{id}/staff", EndpointSpec.management(
                d -> "/api/v1/workspaces/" + d.project().workspaceId() + "/staff",
                f -> Map.of("username", STAFF_PREFIX + UUID.randomUUID().toString().substring(0, 8), "role", "MEMBER",
                        "project_roles", List.of(), "temporary_password", "temporary-pass-1"),
                TenantIsolationIT::assertOwnStaffCreation));
        put(table, HttpMethod.PATCH, "/api/v1/workspaces/{id}/members/{userId}", EndpointSpec.memberManagement(
                (d, user) -> "/api/v1/workspaces/" + d.project().workspaceId() + "/members/" + user,
                f -> Map.of("role", "ADMIN"),
                TenantIsolationIT::assertOwnMemberChange));
        put(table, HttpMethod.DELETE, "/api/v1/workspaces/{id}/members/{userId}", EndpointSpec.memberManagement(
                (d, user) -> "/api/v1/workspaces/" + d.project().workspaceId() + "/members/" + user,
                f -> null,
                TenantIsolationIT::assertOwnMemberRemoval));
        put(table, HttpMethod.POST, "/api/v1/workspaces/{id}/members/{userId}/reset-password",
                EndpointSpec.memberManagement(
                        (d, user) -> "/api/v1/workspaces/" + d.project().workspaceId() + "/members/" + user
                                + "/reset-password",
                        f -> Map.of("temporary_password", "temporary-pass-1"),
                        TenantIsolationIT::assertOwnMemberPasswordReset));
        put(table, HttpMethod.POST, "/api/v1/workspaces/{id}/transfer-ownership", EndpointSpec.management(
                d -> "/api/v1/workspaces/" + d.project().workspaceId() + "/transfer-ownership",
                f -> Map.of("user_id", f.editorB().id()),
                TenantIsolationIT::assertOwnOwnershipTransfer));

        // Invitations (P11 / 19). No mail server is configured here, so a write that reaches the handler
        // answers MAIL_NOT_CONFIGURED; InvitationIT sends them for real.
        put(table, HttpMethod.GET, "/api/v1/workspaces/{id}/invitations", EndpointSpec.management(
                d -> "/api/v1/workspaces/" + d.project().workspaceId() + "/invitations",
                f -> null,
                TenantIsolationIT::assertOwnInvitationList));
        put(table, HttpMethod.POST, "/api/v1/workspaces/{id}/invitations", EndpointSpec.management(
                d -> "/api/v1/workspaces/" + d.project().workspaceId() + "/invitations",
                f -> Map.of("email", "iso-probe@example.test", "role", "MEMBER"),
                TenantIsolationIT::assertOwnInvitationCreation));
        put(table, HttpMethod.DELETE, "/api/v1/workspaces/{id}/invitations/{invitationId}",
                EndpointSpec.invitationManagement(
                        (d, invitation) -> "/api/v1/workspaces/" + d.project().workspaceId() + "/invitations/" + invitation,
                        TenantIsolationIT::assertOwnInvitationRevocation));
        put(table, HttpMethod.POST, "/api/v1/workspaces/{id}/invitations/{invitationId}/resend",
                EndpointSpec.invitationManagement(
                        (d, invitation) -> "/api/v1/workspaces/" + d.project().workspaceId() + "/invitations/" + invitation
                                + "/resend",
                        TenantIsolationIT::assertOwnInvitationResend));

        // Self-account endpoints (always scoped to CurrentUser.id(), even if B's project header is sent)
        put(table, HttpMethod.GET, "/api/v1/auth/profile", EndpointSpec.selfAccount(
                "/api/v1/auth/profile", f -> null, HttpStatus.OK));
        put(table, HttpMethod.PUT, "/api/v1/auth/profile", EndpointSpec.selfAccount(
                "/api/v1/auth/profile",
                f -> Map.of("username", f.ownerA().username()),
                HttpStatus.OK));
        put(table, HttpMethod.POST, "/api/v1/auth/email/verification", EndpointSpec.selfAccount(
                "/api/v1/auth/email/verification",
                f -> null,
                HttpStatus.FORBIDDEN));
        put(table, HttpMethod.DELETE, "/api/v1/auth/email/pending", EndpointSpec.selfAccount(
                "/api/v1/auth/email/pending", f -> null, HttpStatus.NO_CONTENT));
        put(table, HttpMethod.PUT, "/api/v1/auth/password", EndpointSpec.selfAccount(
                "/api/v1/auth/password",
                f -> Map.of("current_password", "wrong-current-pass", "new_password", "new-password-123"),
                HttpStatus.BAD_REQUEST));
        put(table, HttpMethod.POST, "/api/v1/auth/password/setup", EndpointSpec.selfAccount(
                "/api/v1/auth/password/setup", f -> null, HttpStatus.CONFLICT));
        put(table, HttpMethod.POST, "/api/v1/auth/sessions/revoke-all", EndpointSpec.selfAccount(
                "/api/v1/auth/sessions/revoke-all", f -> null, HttpStatus.NO_CONTENT));
        put(table, HttpMethod.POST, "/api/v1/account/delete", EndpointSpec.selfAccount(
                "/api/v1/account/delete",
                f -> Map.of("password", "wrong-current-pass"),
                HttpStatus.UNAUTHORIZED));
        put(table, HttpMethod.GET, "/api/v1/account/identities", EndpointSpec.selfAccount(
                "/api/v1/account/identities", f -> null, HttpStatus.OK));
        put(table, HttpMethod.POST, "/api/v1/account/identities/google", EndpointSpec.selfAccount(
                "/api/v1/account/identities/google",
                f -> Map.of("password", "wrong-current-pass"),
                HttpStatus.SERVICE_UNAVAILABLE));
        put(table, HttpMethod.DELETE, "/api/v1/account/identities/google", EndpointSpec.selfAccount(
                "/api/v1/account/identities/google", f -> null, HttpStatus.NO_CONTENT));
        put(table, HttpMethod.GET, "/api/v1/settings/notifications", EndpointSpec.selfAccount(
                "/api/v1/settings/notifications", f -> null, HttpStatus.OK));
        put(table, HttpMethod.PUT, "/api/v1/settings/notifications", EndpointSpec.selfAccount(
                "/api/v1/settings/notifications",
                f -> Map.of("email_enabled", true, "slack_enabled", false, "push_enabled", false,
                        "mobile_enabled", false, "webhook_enabled", false),
                HttpStatus.OK));
        put(table, HttpMethod.POST, "/api/v1/settings/notifications/test/slack", EndpointSpec.selfAccount(
                "/api/v1/settings/notifications/test/slack",
                f -> Map.of("webhook_url", "http://127.0.0.1/blocked"), HttpStatus.BAD_REQUEST));
        put(table, HttpMethod.POST, "/api/v1/settings/notifications/test/email", EndpointSpec.selfAccount(
                "/api/v1/settings/notifications/test/email", f -> null, HttpStatus.BAD_REQUEST));
        put(table, HttpMethod.POST, "/api/v1/settings/notifications/test/webhook", EndpointSpec.selfAccount(
                "/api/v1/settings/notifications/test/webhook",
                f -> Map.of("webhook_url", "http://127.0.0.1/blocked"), HttpStatus.BAD_REQUEST));
        put(table, HttpMethod.POST, "/api/v1/settings/notifications/test/push", EndpointSpec.selfAccount(
                "/api/v1/settings/notifications/test/push", f -> null, HttpStatus.OK));
        put(table, HttpMethod.GET, "/api/v1/workspaces", EndpointSpec.selfAccount(
                "/api/v1/workspaces", f -> null, HttpStatus.OK, TenantIsolationIT::assertWorkspacesIsolated));
        put(table, HttpMethod.GET, "/api/v1/workspaces/deleted", EndpointSpec.selfAccount(
                "/api/v1/workspaces/deleted", f -> null, HttpStatus.OK, TenantIsolationIT::assertDeletedWorkspacesIsolated));
        // Creating a workspace is for platform administrators only (P11 / 22): a
        // workspace owner is refused whatever project header is sent. WorkspaceManagementIT covers 201.
        put(table, HttpMethod.POST, "/api/v1/workspaces", EndpointSpec.globalAdmin(
                f -> "/api/v1/workspaces", f -> Map.of("name", CREATED_PREFIX + UUID.randomUUID())));

        // B's real invitation token in the hands of A's owner: it was sent to somebody else.
        put(table, HttpMethod.POST, "/api/v1/invitations/accept", EndpointSpec.selfAccount(
                "/api/v1/invitations/accept", f -> Map.of("token", f.foreignInvitation().token()), HttpStatus.CONFLICT,
                (it, body) -> assertThat(body.at("/error/code").asText()).isEqualTo("INVITATION_EMAIL_MISMATCH")));

        // Public auth lifecycle
        put(table, HttpMethod.POST, "/api/v1/invitations/preview", EndpointSpec.publicAuth(
                "/api/v1/invitations/preview",
                f -> Map.of("token", "invalid-probe-token"),
                HttpStatus.BAD_REQUEST));
        put(table, HttpMethod.POST, "/api/v1/invitations/register", EndpointSpec.publicAuth(
                "/api/v1/invitations/register",
                f -> Map.of("token", "invalid-probe-token", "username", "iso-probe-invited", "password", "Probe-Pass-1!"),
                HttpStatus.BAD_REQUEST));
        put(table, HttpMethod.GET, "/api/v1/auth/config", EndpointSpec.publicAuth(
                "/api/v1/auth/config", f -> null, HttpStatus.OK));
        put(table, HttpMethod.POST, "/api/v1/auth/register", EndpointSpec.publicAuth(
                "/api/v1/auth/register",
                f -> Map.of("username", "iso-probe-" + UUID.randomUUID().toString().substring(0, 8),
                        "email", f.ownerB().username() + "@example.test",
                        "password", "Probe-Pass-1!",
                        "account_type", "PERSONAL",
                        "workspace_name", "Probe WS",
                        "locale", "tr"),
                HttpStatus.FORBIDDEN));
        put(table, HttpMethod.POST, "/api/v1/auth/verify-email", EndpointSpec.publicAuth(
                "/api/v1/auth/verify-email",
                f -> Map.of("token", "invalid-probe-token", "password", "Probe-Pass-1!"),
                HttpStatus.FORBIDDEN));
        put(table, HttpMethod.POST, "/api/v1/auth/resend-verification", EndpointSpec.publicAuth(
                "/api/v1/auth/resend-verification",
                f -> Map.of("email", f.ownerB().username() + "@example.test"),
                HttpStatus.FORBIDDEN));
        put(table, HttpMethod.POST, "/api/v1/auth/email/confirm", EndpointSpec.publicAuth(
                "/api/v1/auth/email/confirm",
                f -> Map.of("token", "invalid-probe-token"),
                HttpStatus.BAD_REQUEST));
        put(table, HttpMethod.POST, "/api/v1/auth/email/change/confirm", EndpointSpec.publicAuth(
                "/api/v1/auth/email/change/confirm",
                f -> Map.of("token", "invalid-probe-token"),
                HttpStatus.BAD_REQUEST));
        put(table, HttpMethod.POST, "/api/v1/auth/email/change/preview", EndpointSpec.publicAuth(
                "/api/v1/auth/email/change/preview",
                f -> Map.of("token", "invalid-probe-token"),
                HttpStatus.BAD_REQUEST));
        put(table, HttpMethod.POST, "/api/v1/auth/email/change/cancel", EndpointSpec.publicAuth(
                "/api/v1/auth/email/change/cancel",
                f -> Map.of("token", "invalid-probe-token"),
                HttpStatus.BAD_REQUEST));
        put(table, HttpMethod.POST, "/api/v1/account/delete/confirm", EndpointSpec.publicAuth(
                "/api/v1/account/delete/confirm",
                f -> Map.of("token", "invalid-probe-token"),
                HttpStatus.BAD_REQUEST));
        put(table, HttpMethod.POST, "/api/v1/auth/forgot-password", EndpointSpec.publicAuth(
                "/api/v1/auth/forgot-password",
                f -> Map.of("email", f.ownerB().username() + "@example.test"),
                HttpStatus.FORBIDDEN));
        put(table, HttpMethod.POST, "/api/v1/auth/reset-password", EndpointSpec.publicAuth(
                "/api/v1/auth/reset-password",
                f -> Map.of("token", "invalid-probe-token", "new_password", "Probe-Pass-2!"),
                HttpStatus.FORBIDDEN));
        put(table, HttpMethod.POST, "/api/v1/auth/login", EndpointSpec.publicAuth(
                "/api/v1/auth/login",
                f -> Map.of("username", f.ownerB().username(), "password", "wrong-password"),
                HttpStatus.UNAUTHORIZED));
        put(table, HttpMethod.POST, "/api/v1/auth/refresh", EndpointSpec.publicAuth(
                "/api/v1/auth/refresh", f -> null, HttpStatus.UNAUTHORIZED));
        put(table, HttpMethod.POST, "/api/v1/auth/logout", EndpointSpec.publicAuth(
                "/api/v1/auth/logout", f -> null, HttpStatus.NO_CONTENT));

        return Map.copyOf(table);
    }

    private static void put(Map<EndpointKey, EndpointSpec> table, HttpMethod method, String pattern, EndpointSpec spec) {
        EndpointSpec previous = table.put(new EndpointKey(method, pattern), spec);
        if (previous != null) {
            throw new IllegalStateException("Duplicate endpoint classification: " + method + " " + pattern);
        }
    }

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping handlerMapping;
    @Autowired
    private JwtService jwt;
    @Autowired
    private InAppNotificationService inApp;
    @Autowired
    private LogEventProducer producer;
    @Autowired
    private CollectorOrchestrator collector;
    @Autowired
    private StringRedisTemplate redis;

    private final JdbcTemplate owner = ownerJdbc();
    private TenantFixture tenants;
    private LiveSocketClient sockets;
    private Fixtures fixtures;
    private Map<String, String> foreignProjectBefore;
    private Map<String, String> foreignPlatformBefore;
    private boolean assertForeignUntouched;

    @BeforeEach
    void setUp() {
        tenants = new TenantFixture(owner, jwt);
        sockets = new LiveSocketClient(port, inApp);
        long workspaceA = tenants.workspace();
        long workspaceB = tenants.workspace();
        TenantScope projectA = tenants.project(workspaceA);
        TenantScope projectB = tenants.project(workspaceB);

        User ownerA = tenants.workspaceMember(workspaceA, "OWNER");
        User editorA = tenants.projectMember(projectA, "EDITOR");
        User ownerB = tenants.workspaceMember(workspaceB, "OWNER");
        User editorB = tenants.projectMember(projectB, "EDITOR");

        ProjectData dataA = tenants.seedProjectData(projectA, ownerA.id(), ownerA.username());
        ProjectData dataB = tenants.seedProjectData(projectB, ownerB.id(), ownerB.username());
        // Seed tenant B with distinctive extra counts (1 WARN entry, 1 extra ACTIVE CRITICAL alarm,
        // 1 ACKNOWLEDGED ERROR alarm) so stats assertions detect any cross-tenant leak non-vacuously.
        long foreignExtraEntryId = owner.queryForObject(
                "insert into log_entries (workspace_id, project_id, message, severity, timestamp) "
                        + "values (?, ?, ?, 'WARN', now()) returning id",
                Long.class, projectB.workspaceId(), projectB.projectId(), dataB.marker() + "-extra-warn");
        long foreignExtraActiveAlarmId = owner.queryForObject(
                "insert into alarms (workspace_id, project_id, rule_name, severity, status, message, source_id, triggered_at) "
                        + "values (?, ?, ?, 'CRITICAL', 'ACTIVE', ?, ?, now()) returning id",
                Long.class, projectB.workspaceId(), projectB.projectId(),
                dataB.marker() + "-extra-active", dataB.marker(), dataB.source());
        long foreignExtraAcknowledgedAlarmId = owner.queryForObject(
                "insert into alarms (workspace_id, project_id, rule_name, severity, status, message, source_id, triggered_at) "
                        + "values (?, ?, ?, 'ERROR', 'ACKNOWLEDGED', ?, ?, now()) returning id",
                Long.class, projectB.workspaceId(), projectB.projectId(),
                dataB.marker() + "-extra-ack", dataB.marker(), dataB.source());
        String ownWebhookMarker = "OWN" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String foreignWebhookMarker = "FRN" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        tenants.seedNotificationSettings(ownerA, ownWebhookMarker);
        tenants.seedNotificationSettings(ownerB, foreignWebhookMarker);

        fixtures = new Fixtures(dataA, dataB, ownerA, editorA, ownerB, editorB, foreignWebhookMarker,
                foreignExtraEntryId, foreignExtraActiveAlarmId, foreignExtraAcknowledgedAlarmId,
                tenants.invitation(workspaceB, ownerB));
        foreignProjectBefore = tenants.snapshotProject(projectB);
        foreignPlatformBefore = tenants.snapshotTenantPlatformRows(projectB, List.of(ownerB, editorB));
        assertForeignUntouched = true;
    }

    @AfterEach
    void verifyAndCleanUp() {
        try {
            if (assertForeignUntouched) {
                assertThat(tenants.snapshotProject(fixtures.foreign().project()))
                        .as("tenant B project rows after test").isEqualTo(foreignProjectBefore);
                assertThat(tenants.snapshotTenantPlatformRows(fixtures.foreign().project(),
                        List.of(fixtures.ownerB(), fixtures.editorB())))
                        .as("tenant B platform/membership rows after test").isEqualTo(foreignPlatformBefore);
            }
        } finally {
            redis.delete(List.of(
                    "faultlens:stats:" + fixtures.own().project().projectId() + ":60",
                    "faultlens:stats:" + fixtures.foreign().project().projectId() + ":60"));
            sockets.close();
            owner.update("DELETE FROM users WHERE username LIKE ? OR managed_by_workspace_id = ?", STAFF_PREFIX + "%",
                    fixtures.own().project().workspaceId());
            owner.update("DELETE FROM workspaces WHERE name LIKE ?", CREATED_PREFIX + "%");
            tenants.cleanUp();
        }
    }

    /* ── 1. Runtime endpoint discovery & classification ─────── */

    /** Fails if any new controller endpoint is added without being classified and tested for tenant isolation. */
    @Test
    void everyApplicationEndpointIsClassified() {
        Set<EndpointKey> discovered = discoveredEndpoints();
        Set<EndpointKey> unclassified = new TreeSet<>(discovered);
        unclassified.removeAll(ENDPOINTS.keySet());
        assertThat(unclassified)
                .as("Unclassified application endpoints — add them to TenantIsolationIT.ENDPOINTS with isolation checks")
                .isEmpty();

        Set<EndpointKey> stale = new TreeSet<>(ENDPOINTS.keySet());
        stale.removeAll(discovered);
        assertThat(stale)
                .as("Classified endpoints no longer registered in RequestMappingHandlerMapping")
                .isEmpty();
    }

    /** B's workspace and project rows as the management endpoints could change them. */
    private List<Map<String, Object>> foreignManagementRows() {
        ProjectData foreign = fixtures.foreign();
        return List.of(
                owner.queryForMap("SELECT name, slug, deleted_at FROM workspaces WHERE id = ?",
                        foreign.project().workspaceId()),
                owner.queryForMap("SELECT name, slug, deleted_at FROM projects WHERE id = ?",
                        foreign.project().projectId()));
    }

    /* ── 2. Full HTTP endpoint matrix ───────────────────────── */

    /**
     * Calls every discovered endpoint as workspace A's OWNER using B's ids (with A's project header
     * and with B's project header) and verifies B's database state is untouched afterwards.
     */
    @Test
    void everyClassifiedEndpointIsIsolatedFromForeignTenant() {
        long projectA = fixtures.own().project().projectId();
        long projectB = fixtures.foreign().project().projectId();
        String tokenA = fixtures.ownerA().token();
        List<Map<String, Object>> foreignRowsBefore = foreignManagementRows();

        for (EndpointKey endpoint : discoveredEndpoints()) {
            EndpointSpec spec = ENDPOINTS.get(endpoint);
            assertThat(spec).as("classification for %s", endpoint).isNotNull();
            String path = spec.foreignPath().apply(fixtures);
            Object body = spec.body().apply(fixtures);

            switch (spec.kind()) {
                case PROJECT_SINGLE_READ -> {
                    String ownPath = spec.itemPath().apply(fixtures.own());
                    String unknownPath = spec.itemPath().apply(UNKNOWN_DATA);
                    ResponseEntity<JsonNode> withOwnId = exchangeInProject(projectA, endpoint.method(), ownPath, tokenA, null);
                    assertThat(withOwnId.getStatusCode())
                            .as("%s positive control with own id (%s)", endpoint, ownPath)
                            .isEqualTo(spec.expectedStatusInOwnProject());
                    assertContainsNothingOfForeign(endpoint + " (own)", withOwnId.getBody());

                    ResponseEntity<JsonNode> withForeignId = exchangeInProject(projectA, endpoint.method(), path, tokenA, null);
                    ResponseEntity<JsonNode> withUnknownId = exchangeInProject(projectA, endpoint.method(), unknownPath, tokenA, null);
                    assertThat(withForeignId.getStatusCode()).as("%s with foreign id", endpoint).isEqualTo(HttpStatus.NOT_FOUND);
                    assertThat(withUnknownId.getStatusCode()).as("%s with unknown id", endpoint).isEqualTo(HttpStatus.NOT_FOUND);
                    assertThat(withForeignId.getBody().at("/error/code"))
                            .as("%s error code matches unknown id", endpoint)
                            .isEqualTo(withUnknownId.getBody().at("/error/code"));
                    assertForeignProjectHeaderRefused(endpoint, path, null);
                }
                case PROJECT_SINGLE_WRITE -> {
                    String unknownPath = spec.itemPath().apply(UNKNOWN_DATA);
                    ResponseEntity<JsonNode> withForeignId = exchangeInProject(projectA, endpoint.method(), path, tokenA, body);
                    ResponseEntity<JsonNode> withUnknownId = exchangeInProject(projectA, endpoint.method(), unknownPath, tokenA, body);
                    assertThat(withForeignId.getStatusCode()).as("%s with foreign id", endpoint).isEqualTo(HttpStatus.NOT_FOUND);
                    assertThat(withUnknownId.getStatusCode()).as("%s with unknown id", endpoint).isEqualTo(HttpStatus.NOT_FOUND);
                    assertThat(withForeignId.getBody().at("/error/code"))
                            .as("%s error code matches unknown id", endpoint)
                            .isEqualTo(withUnknownId.getBody().at("/error/code"));
                    assertForeignProjectHeaderRefused(endpoint, path, body);
                }
                case PROJECT_LIST_OR_STATS -> {
                    ResponseEntity<JsonNode> response = exchangeInProject(projectA, endpoint.method(), path, tokenA, null);
                    assertThat(response.getStatusCode()).as("%s in project A", endpoint).isEqualTo(HttpStatus.OK);
                    assertContainsNothingOfForeign(endpoint.toString(), response.getBody());
                    spec.listOrStatsCheck().accept(this, response.getBody());
                    assertForeignProjectHeaderRefused(endpoint, path, null);
                }
                case PROJECT_SCOPED_WRITE -> {
                    ResponseEntity<JsonNode> response = exchangeInProject(projectA, endpoint.method(), path, tokenA, body);
                    assertThat(response.getStatusCode()).as("%s in project A", endpoint)
                            .isEqualTo(spec.expectedStatusInOwnProject());
                    assertForeignProjectHeaderRefused(endpoint, path, body);
                }
                case API_KEY_INGEST -> {
                    ResponseEntity<JsonNode> inA = exchangeInProject(projectA, endpoint.method(), path, tokenA, body);
                    ResponseEntity<JsonNode> inB = exchangeInProject(projectB, endpoint.method(), path, tokenA, body);
                    assertError(inA, HttpStatus.FORBIDDEN, "ACCESS_DENIED", endpoint + " with header A");
                    assertError(inB, HttpStatus.FORBIDDEN, "ACCESS_DENIED", endpoint + " with header B");
                }
                case WORKSPACE_MANAGEMENT -> {
                    String unknownPath = spec.itemPath().apply(UNKNOWN_DATA);
                    for (String header : new String[] {null, Long.toString(projectA), Long.toString(projectB)}) {
                        ResponseEntity<JsonNode> withForeignId = exchangeWithProjectHeader(
                                header, endpoint.method(), path, tokenA, body);
                        ResponseEntity<JsonNode> withUnknownId = exchangeWithProjectHeader(
                                header, endpoint.method(), unknownPath, tokenA, body);
                        assertThat(withForeignId.getStatusCode()).as("%s with foreign id, header %s", endpoint, header)
                                .isEqualTo(HttpStatus.NOT_FOUND);
                        assertThat(withUnknownId.getStatusCode()).as("%s with unknown id, header %s", endpoint, header)
                                .isEqualTo(HttpStatus.NOT_FOUND);
                        assertThat(withForeignId.getBody().at("/error/code"))
                                .as("%s error code matches unknown id, header %s", endpoint, header)
                                .isEqualTo(withUnknownId.getBody().at("/error/code"));
                        assertContainsNothingOfForeign(endpoint + " (foreign id)", withForeignId.getBody());
                    }
                    // Positive control: with own ids the same path reaches the handler.
                    spec.listOrStatsCheck().accept(this, null);
                }
                case GLOBAL_ADMIN -> {
                    ResponseEntity<JsonNode> inA = exchangeInProject(projectA, endpoint.method(), path, tokenA, body);
                    ResponseEntity<JsonNode> inB = exchangeInProject(projectB, endpoint.method(), path, tokenA, body);
                    assertError(inA, HttpStatus.FORBIDDEN, "ACCESS_DENIED", endpoint + " with header A");
                    assertError(inB, HttpStatus.FORBIDDEN, "ACCESS_DENIED", endpoint + " with header B");
                }
                case GLOBAL_AUTHENTICATED -> {
                    ResponseEntity<JsonNode> response = exchangeInProject(projectB, endpoint.method(), path, tokenA, null);
                    assertThat(response.getStatusCode()).as("%s", endpoint).isEqualTo(HttpStatus.OK);
                    assertContainsNothingOfForeign(endpoint.toString(), response.getBody());
                }
                case SELF_ACCOUNT -> {
                    // Even with B's project header, self-account endpoints operate strictly on CurrentUser.id().
                    ResponseEntity<JsonNode> response = exchangeInProject(projectB, endpoint.method(), path, tokenA, body);
                    assertThat(response.getStatusCode()).as("%s", endpoint).isEqualTo(spec.expectedStatusInOwnProject());
                    assertContainsNothingOfForeign(endpoint.toString(), response.getBody());
                    if (spec.listOrStatsCheck() != null) {
                        spec.listOrStatsCheck().accept(this, response.getBody());
                    }
                }
                case PUBLIC_AUTH -> {
                    ResponseEntity<JsonNode> response = exchangeWithProjectHeader(
                            Long.toString(projectB), endpoint.method(), path, null, body);
                    assertThat(response.getStatusCode()).as("%s", endpoint).isEqualTo(spec.expectedStatusInOwnProject());
                    assertContainsNothingOfForeign(endpoint.toString(), response.getBody());
                }
            }
        }

        // The management endpoints answered 404 and, more to the point, wrote nothing: B's workspace
        // and project are as they were (name, slug, deleted_at).
        assertThat(foreignManagementRows()).as("workspace and project of B after every attempt")
                .isEqualTo(foreignRowsBefore);

        // Cross-tenant query filters & mixed own-parent/foreign-child combinations.
        assertEmptyPage("/api/v1/logs?search=" + fixtures.foreign().marker());
        assertEmptyPage("/api/v1/logs?sourceId=" + fixtures.foreign().source());
        assertEmptyPage("/api/v1/analyses?sourceId=" + fixtures.foreign().source());
        assertEmptyPage("/api/v1/deployments?q=" + fixtures.foreign().marker());
        assertEmptyPage("/api/v1/logs/groups?assignee=" + fixtures.ownerB().username());

        assertThat(exchangeInProject(projectA, HttpMethod.PUT,
                "/api/v1/logs/groups/" + fixtures.own().group() + "/comments/" + fixtures.foreign().comment(),
                tokenA, Map.of("body", "hijack")).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(exchangeInProject(projectA, HttpMethod.DELETE,
                "/api/v1/logs/groups/" + fixtures.own().group() + "/comments/" + fixtures.foreign().comment(),
                tokenA, null).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(exchangeInProject(projectA, HttpMethod.POST,
                "/api/v1/logs/groups/" + fixtures.own().group() + "/merge",
                tokenA, Map.of("target_id", fixtures.foreign().group())).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        // Positive controls for every PROJECT_SINGLE_WRITE: run after all read/list/stats checks using
        // a fresh disposable row in project A per endpoint so writes reach their handler (proving the
        // path template cannot match nothing and pass 404 vacuously) while leaving tenant B untouched.
        for (EndpointKey endpoint : discoveredEndpoints()) {
            EndpointSpec spec = ENDPOINTS.get(endpoint);
            if (spec.kind() != EndpointKind.PROJECT_SINGLE_WRITE) {
                continue;
            }
            ProjectData disposableA = tenants.seedProjectData(
                    fixtures.own().project(), fixtures.ownerA().id(), fixtures.ownerA().username());
            String ownPath = spec.itemPath().apply(disposableA);
            Object body = spec.body().apply(fixtures);
            ResponseEntity<JsonNode> withOwnId = exchangeInProject(projectA, endpoint.method(), ownPath, tokenA, body);
            assertThat(withOwnId.getStatusCode())
                    .as("%s positive control with own id (%s)", endpoint, ownPath)
                    .isEqualTo(spec.expectedStatusInOwnProject());
            if (spec.expectedOwnErrorCode() != null) {
                assertThat(withOwnId.getBody().at("/error/code").asText())
                        .as("%s positive control error code", endpoint)
                        .isEqualTo(spec.expectedOwnErrorCode());
            }
            assertContainsNothingOfForeign(endpoint + " (own)", withOwnId.getBody());
        }
    }

    /* ── 3. Membership-changing endpoints (P11 / 8 finding) ─── */

    /**
     * {@code project_members}, {@code workspace_members} and {@code users} have no RLS (ADR 0005),
     * so every membership/user endpoint and project assignee path is verified explicitly here.
     */
    @Test
    void workspaceAdminCannotMutateOrAssignForeignMemberships() {
        long projectA = fixtures.own().project().projectId();
        long projectB = fixtures.foreign().project().projectId();
        String tokenA = fixtures.ownerA().token();

        // No header, A's header, and B's header must all refuse user/membership administration.
        for (String header : new String[] {null, Long.toString(projectA), Long.toString(projectB)}) {
            assertError(exchangeWithProjectHeader(header, HttpMethod.GET, "/api/v1/platform/users", tokenA, null),
                    HttpStatus.FORBIDDEN, "ACCESS_DENIED", "GET /api/v1/users header=" + header);
            assertError(exchangeWithProjectHeader(header, HttpMethod.POST, "/api/v1/platform/users", tokenA,
                    Map.of("username", "injected-" + UUID.randomUUID().toString().substring(0, 8),
                            "role", "ADMIN", "password", "initial-pass-1")),
                    HttpStatus.FORBIDDEN, "ACCESS_DENIED", "POST /api/v1/users header=" + header);
            for (User target : List.of(fixtures.ownerB(), fixtures.editorB())) {
                assertError(exchangeWithProjectHeader(header, HttpMethod.PUT, "/api/v1/platform/users/" + target.id() + "/role",
                        tokenA, Map.of("role", "VIEWER")),
                        HttpStatus.FORBIDDEN, "ACCESS_DENIED", "PUT role header=" + header);
                assertError(exchangeWithProjectHeader(header, HttpMethod.POST,
                        "/api/v1/platform/users/" + target.id() + "/reset-password", tokenA, Map.of("password", "hacked-pass-1")),
                        HttpStatus.FORBIDDEN, "ACCESS_DENIED", "POST reset-password header=" + header);
                assertError(exchangeWithProjectHeader(header, HttpMethod.DELETE, "/api/v1/platform/users/" + target.id(),
                        tokenA, null),
                        HttpStatus.FORBIDDEN, "ACCESS_DENIED", "DELETE user header=" + header);
            }
        }

        // Assignable users in project A contain A's members only, never B's.
        ResponseEntity<JsonNode> assignees = exchangeInProject(projectA, HttpMethod.GET,
                "/api/v1/logs/groups/assignees", tokenA, null);
        assertThat(assignees.getStatusCode()).isEqualTo(HttpStatus.OK);
        List<String> names = new ArrayList<>();
        assignees.getBody().at("/data").forEach(node -> names.add(node.at("/username").asText()));
        assertThat(names)
                .containsExactlyInAnyOrder(fixtures.ownerA().username(), fixtures.editorA().username())
                .doesNotContain(fixtures.ownerB().username(), fixtures.editorB().username());

        // Assigning B's users to A's group is refused identically to an unknown username.
        ResponseEntity<JsonNode> unknownAssignee = exchangeInProject(projectA, HttpMethod.PUT,
                "/api/v1/logs/groups/" + fixtures.own().group() + "/assignee", tokenA,
                Map.of("assignee", "nonexistent-" + UUID.randomUUID()));
        assertError(unknownAssignee, HttpStatus.BAD_REQUEST, "UNKNOWN_USER", "unknown assignee");
        for (User foreignUser : List.of(fixtures.ownerB(), fixtures.editorB())) {
            ResponseEntity<JsonNode> refused = exchangeInProject(projectA, HttpMethod.PUT,
                    "/api/v1/logs/groups/" + fixtures.own().group() + "/assignee", tokenA,
                    Map.of("assignee", foreignUser.username()));
            assertError(refused, HttpStatus.BAD_REQUEST, "UNKNOWN_USER", "foreign assignee " + foreignUser.username());
        }
    }

    /* ── 4. API key isolation (both directions) ─────────────── */

    @Test
    void apiKeysAreConfinedToTheirOwnProjectInBothDirections() {
        assertForeignUntouched = false; // B's own valid keys legitimately ingest/write into B here.
        ProjectData a = fixtures.own();
        ProjectData b = fixtures.foreign();

        String ingestKeyA = createApiKey(a.project(), fixtures.ownerA(),
                Map.of("name", "ingest-a", "scopes", List.of("logs:ingest"), "source_id", a.source()));
        String ingestKeyB = createApiKey(b.project(), fixtures.ownerB(),
                Map.of("name", "ingest-b", "scopes", List.of("logs:ingest"), "source_id", b.source()));
        String readKeyA = createApiKey(a.project(), fixtures.ownerA(),
                Map.of("name", "read-a", "scopes", List.of("logs:read", "alarms:read")));
        String readKeyB = createApiKey(b.project(), fixtures.ownerB(),
                Map.of("name", "read-b", "scopes", List.of("logs:read", "alarms:read")));
        String deployKeyA = createApiKey(a.project(), fixtures.ownerA(),
                Map.of("name", "deploy-a", "scopes", List.of("deployments:write")));
        String deployKeyB = createApiKey(b.project(), fixtures.ownerB(),
                Map.of("name", "deploy-b", "scopes", List.of("deployments:write")));

        // JSON ingest: key B with project A's header ingests only into B, and vice versa.
        String jsonFromB = "key-b-json-" + UUID.randomUUID();
        String jsonFromA = "key-a-json-" + UUID.randomUUID();
        assertThat(exchangeInProject(a.project().projectId(), HttpMethod.POST, "/api/v1/ingest/logs", ingestKeyB,
                List.of(Map.of("message", jsonFromB, "severity", "ERROR"))).getStatusCode())
                .isEqualTo(HttpStatus.ACCEPTED);
        assertThat(exchangeInProject(b.project().projectId(), HttpMethod.POST, "/api/v1/ingest/logs", ingestKeyA,
                List.of(Map.of("message", jsonFromA, "severity", "ERROR"))).getStatusCode())
                .isEqualTo(HttpStatus.ACCEPTED);

        // OTLP JSON & protobuf ingest: key B with project A's header ingests only into B, and vice versa.
        String otlpJsonFromB = "key-b-otlp-json-" + UUID.randomUUID();
        String otlpProtoFromA = "key-a-otlp-proto-" + UUID.randomUUID();
        assertThat(exchangeInProject(a.project().projectId(), HttpMethod.POST, "/v1/logs", ingestKeyB,
                otlpJsonPayload(otlpJsonFromB)).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(sendOtlpProtobuf(b.project().projectId(), ingestKeyA, otlpProtoFromA).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        collector.flushLastSeen();

        awaitStoredInOnlyProject(jsonFromB, b.project().projectId(), a.project().projectId());
        awaitStoredInOnlyProject(otlpJsonFromB, b.project().projectId(), a.project().projectId());
        awaitStoredInOnlyProject(jsonFromA, a.project().projectId(), b.project().projectId());
        awaitStoredInOnlyProject(otlpProtoFromA, a.project().projectId(), b.project().projectId());

        // Read keys: key B with A's header reads only B (404 on A's ids), and vice versa.
        verifyReadKeyIsolation(readKeyB, a.project().projectId(), b, a);
        verifyReadKeyIsolation(readKeyA, b.project().projectId(), a, b);

        // Deployment write keys: key B with A's header writes only into B, and vice versa.
        String svcB = "deploy-b-" + UUID.randomUUID();
        String svcA = "deploy-a-" + UUID.randomUUID();
        assertThat(exchangeInProject(a.project().projectId(), HttpMethod.POST, "/api/v1/deployments", deployKeyB,
                deploymentPayload(svcB)).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(exchangeInProject(b.project().projectId(), HttpMethod.POST, "/api/v1/deployments", deployKeyA,
                deploymentPayload(svcA)).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(owner.queryForList("select project_id from deployments where service_name = ?", Long.class, svcB))
                .containsOnly(b.project().projectId());
        assertThat(owner.queryForList("select project_id from deployments where service_name = ?", Long.class, svcA))
                .containsOnly(a.project().projectId());
    }

    /* ── 5. WebSocket / realtime & in-app notifications ─────── */

    @Test
    void realtimeStreamAndInAppNotificationsNeverCrossTenants() throws Exception {
        assertForeignUntouched = false; // Sends live events into both projects.
        TenantScope projectA = fixtures.own().project();
        TenantScope projectB = fixtures.foreign().project();

        // Cross-tenant WebSocket subscriptions are refused at handshake (403).
        assertThat(sockets.handshakeStatus(fixtures.ownerA(), "?project=" + projectB.projectId())).isEqualTo(403);
        assertThat(sockets.handshakeStatus(fixtures.ownerB(), "?project=" + projectA.projectId())).isEqualTo(403);

        LiveSocket socketA = sockets.connect(fixtures.ownerA(), projectA);
        LiveSocket socketB = sockets.connect(fixtures.ownerB(), projectB);

        String markerB = "LiveB" + UUID.randomUUID().toString().replace("-", "");
        String markerA = "LiveA" + UUID.randomUUID().toString().replace("-", "");
        sendError(new ProjectSource(fixtures.foreign().source(), projectB), markerB);
        socketB.awaitMessage(markerB);
        sendError(new ProjectSource(fixtures.own().source(), projectA), markerA);
        socketA.awaitMessage(markerA);

        assertThat(socketA.received(markerB)).as("project A socket must not receive project B log").isFalse();
        assertThat(socketB.received(markerA)).as("project B socket must not receive project A log").isFalse();

        // In-app push test notification goes only to the caller, never to the other tenant's user.
        assertThat(exchange(HttpMethod.POST, "/api/v1/settings/notifications/test/push",
                fixtures.ownerB().token(), null).getStatusCode()).isEqualTo(HttpStatus.OK);
        socketB.awaitMessage(fixtures.ownerB().username());
        assertThat(exchange(HttpMethod.POST, "/api/v1/settings/notifications/test/push",
                fixtures.ownerA().token(), null).getStatusCode()).isEqualTo(HttpStatus.OK);
        socketA.awaitMessage(fixtures.ownerA().username());

        assertThat(socketA.received(fixtures.ownerB().username()))
                .as("project A socket must not receive owner B's in-app push").isFalse();
        assertThat(socketB.received(fixtures.ownerA().username()))
                .as("project B socket must not receive owner A's in-app push").isFalse();
    }

    /* ── 6. Statistics cache isolation ──────────────────────── */

    @Test
    void statisticsCacheIsKeyedByProjectAndNeverCrossServed() {
        TenantScope projectA = fixtures.own().project();
        TenantScope projectB = fixtures.foreign().project();
        int window = 43; // Distinct from default 60m so this test always starts with cold keys.
        String keyA = "faultlens:stats:" + projectA.projectId() + ":" + window;
        String keyB = "faultlens:stats:" + projectB.projectId() + ":" + window;

        redis.delete(List.of(keyA, keyB));
        try {
            JsonNode statsA = exchangeInProject(projectA.projectId(), HttpMethod.GET,
                    "/api/v1/logs/stats?windowMinutes=" + window, fixtures.ownerA().token(), null)
                    .getBody().at("/data");
            assertThat(statsA.at("/ERROR").asLong()).isEqualTo(2);
            assertThat(statsA.at("/WARN").asLong()).isZero();
            assertThat(statsA.at("/total").asLong()).isEqualTo(2);
            assertThat(redis.opsForValue().get(keyA)).as("Redis key for project A").isNotNull();

            // Immediately query B with the same window: must compute B's stats, never serve A's cached value.
            JsonNode statsB = exchangeInProject(projectB.projectId(), HttpMethod.GET,
                    "/api/v1/logs/stats?windowMinutes=" + window, fixtures.ownerB().token(), null)
                    .getBody().at("/data");
            assertThat(statsB.at("/ERROR").asLong()).isEqualTo(2);
            assertThat(statsB.at("/WARN").asLong()).isEqualTo(1);
            assertThat(statsB.at("/total").asLong()).isEqualTo(3);
            assertThat(redis.opsForValue().get(keyB)).as("Redis key for project B").isNotNull();

            // Poison each cache key with a distinct sentinel to prove hits are strictly project-keyed both ways.
            redis.opsForValue().set(keyA, "{\"ERROR\":777,\"total\":777}", Duration.ofMinutes(1));
            redis.opsForValue().set(keyB, "{\"ERROR\":888,\"total\":888}", Duration.ofMinutes(1));

            assertThat(exchangeInProject(projectA.projectId(), HttpMethod.GET,
                    "/api/v1/logs/stats?windowMinutes=" + window, fixtures.ownerA().token(), null)
                    .getBody().at("/data/total").asLong()).isEqualTo(777);
            assertThat(exchangeInProject(projectB.projectId(), HttpMethod.GET,
                    "/api/v1/logs/stats?windowMinutes=" + window, fixtures.ownerB().token(), null)
                    .getBody().at("/data/total").asLong()).isEqualTo(888);

            // Alarm stats also stay project-scoped.
            JsonNode alarmsA = exchangeInProject(projectA.projectId(), HttpMethod.GET,
                    "/api/v1/alarms/stats", fixtures.ownerA().token(), null).getBody().at("/data");
            JsonNode alarmsB = exchangeInProject(projectB.projectId(), HttpMethod.GET,
                    "/api/v1/alarms/stats", fixtures.ownerB().token(), null).getBody().at("/data");
            assertThat(alarmsA.at("/active").asLong()).isEqualTo(1);
            assertThat(alarmsA.at("/acknowledged").asLong()).isZero();
            assertThat(alarmsA.at("/open_critical").asLong()).isEqualTo(1);
            assertThat(alarmsB.at("/active").asLong()).isEqualTo(2);
            assertThat(alarmsB.at("/acknowledged").asLong()).isEqualTo(1);
            assertThat(alarmsB.at("/open_critical").asLong()).isEqualTo(2);
        } finally {
            redis.delete(List.of(keyA, keyB));
        }
    }

    /* ── Helpers ────────────────────────────────────────────── */

    private Set<EndpointKey> discoveredEndpoints() {
        Set<EndpointKey> endpoints = new TreeSet<>(Comparator.naturalOrder());
        for (Map.Entry<RequestMappingInfo, HandlerMethod> entry : handlerMapping.getHandlerMethods().entrySet()) {
            if (!entry.getValue().getBeanType().getPackageName().startsWith("com.faultlens.")) {
                continue;
            }
            RequestMappingInfo info = entry.getKey();
            Set<String> patterns = info.getPatternValues();
            assertThat(patterns)
                    .as("Mapping on %s declares no path patterns", entry.getValue())
                    .isNotEmpty();
            Set<RequestMethod> methods = info.getMethodsCondition().getMethods();
            assertThat(methods)
                    .as("Mapping %s on %s declares no HTTP methods — declare explicit HTTP methods so it cannot escape classification",
                            patterns, entry.getValue())
                    .isNotEmpty();
            for (String pattern : patterns) {
                for (RequestMethod requestMethod : methods) {
                    endpoints.add(new EndpointKey(HttpMethod.valueOf(requestMethod.name()), pattern));
                }
            }
        }
        assertThat(endpoints).as("discovered application endpoints").isNotEmpty();
        return endpoints;
    }

    private void assertPagedIds(String context, JsonNode body, List<Long> expectedOwnIds,
                                List<Long> forbiddenForeignIds, String expectedOwnMarker) {
        assertThat(body.toString()).as("%s must serialize own marker (non-vacuous check)", context)
                .contains(expectedOwnMarker);
        List<Long> ids = extractIds(body.at("/data/content"));
        assertThat(ids).as("%s own ids", context).containsAll(expectedOwnIds);
        assertThat(ids).as("%s must not contain foreign ids", context).doesNotContainAnyElementsOf(forbiddenForeignIds);
    }

    private void assertArrayIds(String context, JsonNode body, List<Long> expectedOwnIds,
                                List<Long> forbiddenForeignIds, String expectedOwnMarker) {
        assertThat(body.toString()).as("%s must serialize own marker (non-vacuous check)", context)
                .contains(expectedOwnMarker);
        List<Long> ids = extractIds(body.at("/data"));
        assertThat(ids).as("%s own ids", context).containsAll(expectedOwnIds);
        assertThat(ids).as("%s must not contain foreign ids", context).doesNotContainAnyElementsOf(forbiddenForeignIds);
    }

    private void assertAssigneesIsolated(JsonNode body) {
        List<String> usernames = new ArrayList<>();
        body.at("/data").forEach(node -> usernames.add(node.at("/username").asText()));
        assertThat(usernames)
                .as("GET /api/v1/logs/groups/assignees")
                .containsExactlyInAnyOrder(fixtures.ownerA().username(), fixtures.editorA().username())
                .doesNotContain(fixtures.ownerB().username(), fixtures.editorB().username());
    }

    /** A's owner renames A's workspace; a project editor of A may not. */
    private void assertOwnWorkspaceManagement(JsonNode ignored) {
        String path = "/api/v1/workspaces/" + fixtures.own().project().workspaceId();
        String name = "renamed-" + UUID.randomUUID();
        ResponseEntity<JsonNode> renamed = exchange(HttpMethod.PATCH, path, fixtures.ownerA().token(), Map.of("name", name));
        assertThat(renamed.getStatusCode()).as("PATCH %s as owner", path).isEqualTo(HttpStatus.OK);
        assertThat(renamed.getBody().at("/data/name").asText()).isEqualTo(name);
        assertError(exchange(HttpMethod.PATCH, path, fixtures.editorA().token(), Map.of("name", "nope")),
                HttpStatus.FORBIDDEN, "ACCESS_DENIED", "PATCH " + path + " as editor");
    }

    /** Deletes a disposable company workspace of A: A's own workspace stays for the other checks. */
    private void assertOwnWorkspaceDeletion(JsonNode ignored) {
        String name = CREATED_PREFIX + "del-" + UUID.randomUUID().toString().substring(0, 8);
        String slug = "iso-del-" + UUID.randomUUID().toString().substring(0, 8);
        long disposable = owner.queryForObject(
                "INSERT INTO workspaces (slug, name, type) VALUES (?, ?, 'COMPANY') RETURNING id",
                Long.class, slug, name);
        tenants.joinWorkspace(fixtures.ownerA(), disposable, "OWNER");
        tenants.joinWorkspace(fixtures.editorA(), disposable, "MEMBER");
        String path = "/api/v1/workspaces/" + disposable;

        assertError(exchange(HttpMethod.DELETE, path + "?confirm_name=" + name, fixtures.editorA().token(), null),
                HttpStatus.FORBIDDEN, "ACCESS_DENIED", "DELETE " + path + " as member");
        assertError(exchange(HttpMethod.DELETE, path, fixtures.ownerA().token(), null),
                HttpStatus.BAD_REQUEST, "CONFIRMATION_MISMATCH", "DELETE " + path + " without confirm_name");
        assertThat(exchange(HttpMethod.DELETE, path + "?confirm_name=" + name, fixtures.ownerA().token(), null)
                .getStatusCode()).as("DELETE %s as owner", path).isEqualTo(HttpStatus.NO_CONTENT);
    }

    /** Deletes and restores a disposable company workspace of A; a non-owner gets 404 on restore. */
    private void assertOwnWorkspaceRestore(JsonNode ignored) {
        String name = CREATED_PREFIX + "res-" + UUID.randomUUID().toString().substring(0, 8);
        String slug = "iso-res-" + UUID.randomUUID().toString().substring(0, 8);
        long disposable = owner.queryForObject(
                "INSERT INTO workspaces (slug, name, type) VALUES (?, ?, 'COMPANY') RETURNING id",
                Long.class, slug, name);
        tenants.joinWorkspace(fixtures.ownerA(), disposable, "OWNER");
        tenants.joinWorkspace(fixtures.editorA(), disposable, "MEMBER");
        String base = "/api/v1/workspaces/" + disposable;
        try {
            assertThat(exchange(HttpMethod.DELETE, base + "?confirm_name=" + name, fixtures.ownerA().token(), null)
                    .getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
            assertError(exchange(HttpMethod.POST, base + "/restore", fixtures.editorA().token(), null),
                    HttpStatus.NOT_FOUND, "WORKSPACE_NOT_FOUND", "POST restore as non-owner");
            ResponseEntity<JsonNode> restored = exchange(HttpMethod.POST, base + "/restore",
                    fixtures.ownerA().token(), null);
            assertThat(restored.getStatusCode()).as("POST %s/restore as owner", base).isEqualTo(HttpStatus.OK);
            assertThat(restored.getBody().at("/data/id").asLong()).isEqualTo(disposable);
        } finally {
            owner.update("DELETE FROM workspaces WHERE id = ?", disposable);
        }
    }

    private void assertDeletedWorkspacesIsolated(JsonNode body) {
        List<Long> ids = extractIds(body.at("/data"));
        assertThat(ids).as("GET /api/v1/workspaces/deleted must never include tenant B")
                .doesNotContain(fixtures.foreign().project().workspaceId());
    }

    /** A's workspace is a company already (the owner is told so); a member of A may not even ask. */
    private void assertOwnConversionToCompany(JsonNode ignored) {
        String path = "/api/v1/workspaces/" + fixtures.own().project().workspaceId() + "/convert-to-company";
        assertError(exchange(HttpMethod.POST, path, fixtures.ownerA().token(), null), HttpStatus.CONFLICT,
                "ALREADY_COMPANY", "POST " + path + " as owner");
        assertError(exchange(HttpMethod.POST, path, fixtures.editorA().token(), null), HttpStatus.FORBIDDEN,
                "ACCESS_DENIED", "POST " + path + " as editor");
    }

    private void assertOwnProjectCreation(JsonNode ignored) {
        String path = "/api/v1/workspaces/" + fixtures.own().project().workspaceId() + "/projects";
        ResponseEntity<JsonNode> created = exchange(HttpMethod.POST, path, fixtures.ownerA().token(),
                Map.of("name", "extra-" + UUID.randomUUID()));
        assertThat(created.getStatusCode()).as("POST %s as owner", path).isEqualTo(HttpStatus.CREATED);
        assertThat(created.getBody().at("/data/role").asText()).isEqualTo("ADMIN");
        assertError(exchange(HttpMethod.POST, path, fixtures.editorA().token(), Map.of("name", "nope")),
                HttpStatus.FORBIDDEN, "ACCESS_DENIED", "POST " + path + " as editor");
    }

    private void assertOwnProjectRename(JsonNode ignored) {
        String path = "/api/v1/projects/" + fixtures.own().project().projectId();
        String name = "renamed-" + UUID.randomUUID();
        ResponseEntity<JsonNode> renamed = exchange(HttpMethod.PATCH, path, fixtures.ownerA().token(), Map.of("name", name));
        assertThat(renamed.getStatusCode()).as("PATCH %s as owner", path).isEqualTo(HttpStatus.OK);
        assertThat(renamed.getBody().at("/data/name").asText()).isEqualTo(name);
        assertError(exchange(HttpMethod.PATCH, path, fixtures.editorA().token(), Map.of("name", "nope")),
                HttpStatus.FORBIDDEN, "ACCESS_DENIED", "PATCH " + path + " as editor");
    }

    /** Deletes a project of A made for the purpose: A's own project has to stay for the other checks. */
    private void assertOwnProjectDeletion(JsonNode ignored) {
        String name = "disposable-" + UUID.randomUUID();
        ResponseEntity<JsonNode> created = exchange(HttpMethod.POST,
                "/api/v1/workspaces/" + fixtures.own().project().workspaceId() + "/projects", fixtures.ownerA().token(),
                Map.of("name", name));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String path = "/api/v1/projects/" + created.getBody().at("/data/id").asLong();

        assertError(exchange(HttpMethod.DELETE, path + "?confirm_name=" + name, fixtures.editorA().token(), null),
                HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND", "DELETE " + path + " as an editor without access");
        assertError(exchange(HttpMethod.DELETE, path, fixtures.ownerA().token(), null),
                HttpStatus.BAD_REQUEST, "CONFIRMATION_MISMATCH", "DELETE " + path + " without the name");
        assertThat(exchange(HttpMethod.DELETE, path + "?confirm_name=" + name, fixtures.ownerA().token(), null)
                .getStatusCode()).as("DELETE %s as owner", path).isEqualTo(HttpStatus.NO_CONTENT);
    }

    private String ownMembersPath() {
        return "/api/v1/workspaces/" + fixtures.own().project().workspaceId() + "/members";
    }

    /** A staff account of A made through the API (removed in the clean-up), with its id. */
    private long createOwnStaff() {
        ResponseEntity<JsonNode> created = exchange(HttpMethod.POST,
                "/api/v1/workspaces/" + fixtures.own().project().workspaceId() + "/staff", fixtures.ownerA().token(),
                Map.of("username", STAFF_PREFIX + UUID.randomUUID().toString().substring(0, 8), "role", "MEMBER",
                        "project_roles", List.of(), "temporary_password", "temporary-pass-1"));
        assertThat(created.getStatusCode()).as("staff account of A").isEqualTo(HttpStatus.CREATED);
        return created.getBody().at("/data/user_id").asLong();
    }

    /** A's owner lists A's members, nobody of B; a member of A may not. */
    private void assertOwnMemberList(JsonNode ignored) {
        ResponseEntity<JsonNode> listed = exchange(HttpMethod.GET, ownMembersPath(), fixtures.ownerA().token(), null);
        assertThat(listed.getStatusCode()).as("GET members as owner").isEqualTo(HttpStatus.OK);
        List<Long> ids = new ArrayList<>();
        listed.getBody().at("/data").forEach(member -> ids.add(member.at("/user_id").asLong()));
        assertThat(ids).contains(fixtures.ownerA().id(), fixtures.editorA().id())
                .doesNotContain(fixtures.ownerB().id(), fixtures.editorB().id());
        assertContainsNothingOfForeign("GET members (own)", listed.getBody());
        assertError(exchange(HttpMethod.GET, ownMembersPath(), fixtures.editorA().token(), null),
                HttpStatus.FORBIDDEN, "ACCESS_DENIED", "GET members as a member");
    }

    /** A's owner makes a staff account of A; a member may not, and a project of B cannot be given to it. */
    private void assertOwnStaffCreation(JsonNode ignored) {
        long staff = createOwnStaff();
        assertThat(owner.queryForObject("SELECT managed_by_workspace_id FROM users WHERE id = ?", Long.class, staff))
                .isEqualTo(fixtures.own().project().workspaceId());
        String path = "/api/v1/workspaces/" + fixtures.own().project().workspaceId() + "/staff";
        assertError(exchange(HttpMethod.POST, path, fixtures.editorA().token(),
                Map.of("username", STAFF_PREFIX + "nope", "role", "MEMBER", "temporary_password", "temporary-pass-1")),
                HttpStatus.FORBIDDEN, "ACCESS_DENIED", "POST staff as a member");
        assertError(exchange(HttpMethod.POST, path, fixtures.ownerA().token(),
                Map.of("username", STAFF_PREFIX + "foreign-project", "role", "MEMBER", "temporary_password",
                        "temporary-pass-1", "project_roles", List.of(Map.of("project_id",
                                fixtures.foreign().project().projectId(), "role", "VIEWER")))),
                HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND", "POST staff with a project of B");
    }

    /** A's owner changes a member of A; B's member is not one of A's; a member of A changes nobody. */
    private void assertOwnMemberChange(JsonNode ignored) {
        Map<String, Object> sameRoles = Map.of("project_roles", List.of(Map.of(
                "project_id", fixtures.own().project().projectId(), "role", "EDITOR")));
        ResponseEntity<JsonNode> changed = exchange(HttpMethod.PATCH, ownMembersPath() + "/" + fixtures.editorA().id(),
                fixtures.ownerA().token(), sameRoles);
        assertThat(changed.getStatusCode()).as("PATCH own member").isEqualTo(HttpStatus.OK);
        assertError(exchange(HttpMethod.PATCH, ownMembersPath() + "/" + fixtures.editorB().id(),
                fixtures.ownerA().token(), sameRoles), HttpStatus.NOT_FOUND, "MEMBER_NOT_FOUND", "PATCH B's member via A");
        assertError(exchange(HttpMethod.PATCH, ownMembersPath() + "/" + fixtures.ownerA().id(),
                fixtures.editorA().token(), Map.of("role", "MEMBER")), HttpStatus.FORBIDDEN, "ACCESS_DENIED",
                "PATCH as a member");
    }

    /** A's owner removes a member of A made for the purpose; B's member cannot be removed through A. */
    private void assertOwnMemberRemoval(JsonNode ignored) {
        User disposable = tenants.workspaceMember(fixtures.own().project().workspaceId(), "MEMBER");
        assertThat(exchange(HttpMethod.DELETE, ownMembersPath() + "/" + disposable.id(), fixtures.ownerA().token(), null)
                .getStatusCode()).as("DELETE own member").isEqualTo(HttpStatus.NO_CONTENT);
        assertError(exchange(HttpMethod.DELETE, ownMembersPath() + "/" + fixtures.editorB().id(),
                fixtures.ownerA().token(), null), HttpStatus.NOT_FOUND, "MEMBER_NOT_FOUND", "DELETE B's member via A");
        assertError(exchange(HttpMethod.DELETE, ownMembersPath() + "/" + fixtures.ownerA().id(),
                fixtures.editorA().token(), null), HttpStatus.FORBIDDEN, "ACCESS_DENIED", "DELETE as a member");
    }

    /** A's owner resets A's staff account; not an invited member of A, nor B's member through A. */
    private void assertOwnMemberPasswordReset(JsonNode ignored) {
        long staff = createOwnStaff();
        Map<String, Object> body = Map.of("temporary_password", "temporary-pass-2");
        assertThat(exchange(HttpMethod.POST, ownMembersPath() + "/" + staff + "/reset-password",
                fixtures.ownerA().token(), body).getStatusCode()).as("reset own staff").isEqualTo(HttpStatus.NO_CONTENT);
        assertError(exchange(HttpMethod.POST, ownMembersPath() + "/" + fixtures.editorA().id() + "/reset-password",
                fixtures.ownerA().token(), body), HttpStatus.FORBIDDEN, "NOT_MANAGED", "reset an invited member");
        assertError(exchange(HttpMethod.POST, ownMembersPath() + "/" + fixtures.editorB().id() + "/reset-password",
                fixtures.ownerA().token(), body), HttpStatus.NOT_FOUND, "MEMBER_NOT_FOUND", "reset B's member via A");
    }

    /** A's owner hands A to a member made for the purpose, who hands it back; B's member is no member of A. */
    private void assertOwnOwnershipTransfer(JsonNode ignored) {
        long workspace = fixtures.own().project().workspaceId();
        String path = "/api/v1/workspaces/" + workspace + "/transfer-ownership";
        assertError(exchange(HttpMethod.POST, path, fixtures.ownerA().token(), Map.of("user_id", fixtures.editorB().id())),
                HttpStatus.NOT_FOUND, "MEMBER_NOT_FOUND", "transfer to B's member");
        User heir = tenants.workspaceMember(workspace, "MEMBER");
        assertThat(exchange(HttpMethod.POST, path, fixtures.ownerA().token(), Map.of("user_id", heir.id()))
                .getStatusCode()).as("transfer own workspace").isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(exchange(HttpMethod.POST, path, heir.token(), Map.of("user_id", fixtures.ownerA().id()))
                .getStatusCode()).as("hand it back").isEqualTo(HttpStatus.NO_CONTENT);
        owner.update("DELETE FROM workspace_members WHERE workspace_id = ? AND user_id = ?", workspace, heir.id());
        assertThat(owner.queryForObject("SELECT role FROM workspace_members WHERE workspace_id = ? AND user_id = ?",
                String.class, workspace, fixtures.ownerA().id())).isEqualTo("OWNER");
    }

    private String ownInvitationsPath() {
        return "/api/v1/workspaces/" + fixtures.own().project().workspaceId() + "/invitations";
    }

    /** A's owner reads the usage of A (the fixture workspace has two projects at most), a member of A may not. */
    private void assertOwnUsage(JsonNode ignored) {
        String path = "/api/v1/workspaces/" + fixtures.own().project().workspaceId() + "/usage";
        ResponseEntity<JsonNode> usage = exchange(HttpMethod.GET, path, fixtures.ownerA().token(), null);
        assertThat(usage.getStatusCode()).as("GET usage as owner").isEqualTo(HttpStatus.OK);
        assertThat(usage.getBody().at("/data/projects/used").asLong()).isPositive();
        assertError(exchange(HttpMethod.GET, path, fixtures.editorA().token(), null),
                HttpStatus.FORBIDDEN, "ACCESS_DENIED", "GET usage as a member");
    }

    /** A's owner lists A's invitation, not B's; a member of A may not. */
    private void assertOwnInvitationList(JsonNode ignored) {
        Invited own = tenants.invitation(fixtures.own().project().workspaceId(), fixtures.ownerA());
        ResponseEntity<JsonNode> listed = exchange(HttpMethod.GET, ownInvitationsPath(), fixtures.ownerA().token(), null);
        assertThat(listed.getStatusCode()).as("GET invitations as owner").isEqualTo(HttpStatus.OK);
        assertThat(extractIds(listed.getBody().at("/data"))).contains(own.id())
                .doesNotContain(fixtures.foreignInvitation().id());
        assertContainsNothingOfForeign("GET invitations (own)", listed.getBody());
        assertError(exchange(HttpMethod.GET, ownInvitationsPath(), fixtures.editorA().token(), null),
                HttpStatus.FORBIDDEN, "ACCESS_DENIED", "GET invitations as a member");
    }

    private void assertOwnInvitationCreation(JsonNode ignored) {
        Map<String, Object> body = Map.of("email", "iso-probe@example.test", "role", "MEMBER");
        assertError(exchange(HttpMethod.POST, ownInvitationsPath(), fixtures.ownerA().token(), body),
                HttpStatus.CONFLICT, "MAIL_NOT_CONFIGURED", "POST invitations as owner");
        assertThat(owner.queryForObject("SELECT count(*) FROM workspace_invitations WHERE email = 'iso-probe@example.test'",
                Long.class)).as("nothing is written without mail").isZero();
        assertError(exchange(HttpMethod.POST, ownInvitationsPath(), fixtures.editorA().token(), body),
                HttpStatus.FORBIDDEN, "ACCESS_DENIED", "POST invitations as a member");
    }

    /** A's owner revokes A's invitation; B's is unknown through A; a member of A revokes nothing. */
    private void assertOwnInvitationRevocation(JsonNode ignored) {
        String own = ownInvitationsPath() + "/" + tenants.invitation(fixtures.own().project().workspaceId(),
                fixtures.ownerA()).id();
        assertError(exchange(HttpMethod.DELETE, own, fixtures.editorA().token(), null),
                HttpStatus.FORBIDDEN, "ACCESS_DENIED", "DELETE invitation as a member");
        assertError(exchange(HttpMethod.DELETE, ownInvitationsPath() + "/" + fixtures.foreignInvitation().id(),
                fixtures.ownerA().token(), null), HttpStatus.NOT_FOUND, "INVITATION_NOT_FOUND", "DELETE B's invitation via A");
        assertThat(exchange(HttpMethod.DELETE, own, fixtures.ownerA().token(), null).getStatusCode())
                .as("DELETE own invitation").isEqualTo(HttpStatus.NO_CONTENT);
    }

    private void assertOwnInvitationResend(JsonNode ignored) {
        Invited invitation = tenants.invitation(fixtures.own().project().workspaceId(), fixtures.ownerA());
        String own = ownInvitationsPath() + "/" + invitation.id() + "/resend";
        String row = "SELECT to_jsonb(i)::text FROM workspace_invitations i WHERE id = ?";
        String before = owner.queryForObject(row, String.class, invitation.id());
        assertError(exchange(HttpMethod.POST, own, fixtures.ownerA().token(), null),
                HttpStatus.CONFLICT, "MAIL_NOT_CONFIGURED", "resend own invitation");
        assertError(exchange(HttpMethod.POST, own, fixtures.editorA().token(), null),
                HttpStatus.FORBIDDEN, "ACCESS_DENIED", "resend as a member");
        assertThat(owner.queryForObject(row, String.class, invitation.id())).as("the old link still works").isEqualTo(before);
    }

    private void assertWorkspacesIsolated(JsonNode body) {
        List<Long> workspaceIds = extractIds(body.at("/data"));
        assertThat(workspaceIds)
                .as("GET /api/v1/workspaces workspace ids for ownerA")
                .containsExactly(fixtures.own().project().workspaceId())
                .doesNotContain(fixtures.foreign().project().workspaceId());
        List<Long> projectIds = new ArrayList<>();
        body.at("/data").forEach(ws -> projectIds.addAll(extractIds(ws.at("/projects"))));
        assertThat(projectIds)
                .as("GET /api/v1/workspaces project ids for ownerA")
                .containsExactly(fixtures.own().project().projectId())
                .doesNotContain(fixtures.foreign().project().projectId());
    }

    private void assertGroupEntriesIsolated(JsonNode foreignGroupResponse) {
        assertThat(extractIds(foreignGroupResponse.at("/data/content")))
                .as("GET /api/v1/logs/groups/{foreign}/entries must be empty")
                .isEmpty();

        // Positive control with A's own group id using the exact same path template.
        EndpointSpec spec = ENDPOINTS.get(new EndpointKey(HttpMethod.GET, "/api/v1/logs/groups/{id}/entries"));
        String ownPath = spec.itemPath().apply(fixtures.own());
        ResponseEntity<JsonNode> ownResponse = exchangeInProject(fixtures.own().project().projectId(),
                HttpMethod.GET, ownPath, fixtures.ownerA().token(), null);
        assertThat(ownResponse.getStatusCode()).as("GET %s positive control", ownPath).isEqualTo(HttpStatus.OK);
        assertContainsNothingOfForeign("GET " + ownPath + " (own)", ownResponse.getBody());
        assertPagedIds("GET " + ownPath + " (own)", ownResponse.getBody(),
                List.of(fixtures.own().entry()), fixtures.allForeignLogEntryIds(), fixtures.own().marker());
    }

    private void assertLogStatsIsolated(JsonNode ownStatsBody) {
        JsonNode ownData = ownStatsBody.at("/data");
        assertThat(ownData.at("/ERROR").asLong()).as("project A log stats ERROR").isEqualTo(2);
        assertThat(ownData.at("/WARN").asLong()).as("project A log stats WARN").isZero();
        assertThat(ownData.at("/total").asLong()).as("project A log stats total").isEqualTo(2);

        ResponseEntity<JsonNode> foreignResponse = exchangeInProject(fixtures.foreign().project().projectId(),
                HttpMethod.GET, "/api/v1/logs/stats?windowMinutes=60", fixtures.ownerB().token(), null);
        assertThat(foreignResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode foreignData = foreignResponse.getBody().at("/data");
        assertThat(foreignData.at("/ERROR").asLong()).as("project B log stats ERROR").isEqualTo(2);
        assertThat(foreignData.at("/WARN").asLong()).as("project B log stats WARN").isEqualTo(1);
        assertThat(foreignData.at("/total").asLong()).as("project B log stats total").isEqualTo(3);
    }

    private void assertAlarmStatsIsolated(JsonNode ownStatsBody) {
        JsonNode ownData = ownStatsBody.at("/data");
        assertThat(ownData.at("/active").asLong()).as("project A alarm stats active").isEqualTo(1);
        assertThat(ownData.at("/acknowledged").asLong()).as("project A alarm stats acknowledged").isZero();
        assertThat(ownData.at("/resolved").asLong()).as("project A alarm stats resolved").isZero();
        assertThat(ownData.at("/open_critical").asLong()).as("project A alarm stats open_critical").isEqualTo(1);

        ResponseEntity<JsonNode> foreignResponse = exchangeInProject(fixtures.foreign().project().projectId(),
                HttpMethod.GET, "/api/v1/alarms/stats", fixtures.ownerB().token(), null);
        assertThat(foreignResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode foreignData = foreignResponse.getBody().at("/data");
        assertThat(foreignData.at("/active").asLong()).as("project B alarm stats active").isEqualTo(2);
        assertThat(foreignData.at("/acknowledged").asLong()).as("project B alarm stats acknowledged").isEqualTo(1);
        assertThat(foreignData.at("/resolved").asLong()).as("project B alarm stats resolved").isZero();
        assertThat(foreignData.at("/open_critical").asLong()).as("project B alarm stats open_critical").isEqualTo(2);
    }

    private static List<Long> extractIds(JsonNode array) {
        assertThat(array.isArray()).as("expected JSON array, got %s", array).isTrue();
        List<Long> ids = new ArrayList<>();
        array.forEach(node -> {
            assertThat(node.hasNonNull("id")).as("expected id field in %s", node).isTrue();
            ids.add(node.at("/id").asLong());
        });
        return ids;
    }

    private void assertForeignProjectHeaderRefused(EndpointKey endpoint, String path, Object body) {
        ResponseEntity<JsonNode> response = exchangeInProject(fixtures.foreign().project().projectId(),
                endpoint.method(), path, fixtures.ownerA().token(), body);
        assertError(response, HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND", endpoint + " with foreign project header");
    }

    private void assertContainsNothingOfForeign(String context, JsonNode body) {
        if (body == null || body.isMissingNode() || body.isNull()) {
            return;
        }
        String json = body.toString();
        assertThat(json).as("%s must not contain tenant B marker", context).doesNotContain(fixtures.foreign().marker());
        assertThat(json).as("%s must not contain tenant B owner username", context).doesNotContain(fixtures.ownerB().username());
        assertThat(json).as("%s must not contain tenant B editor username", context).doesNotContain(fixtures.editorB().username());
        assertThat(json).as("%s must not contain tenant B webhook marker", context).doesNotContain(fixtures.foreignWebhookMarker());
    }

    private void assertEmptyPage(String path) {
        ResponseEntity<JsonNode> response = exchangeInProject(fixtures.own().project().projectId(),
                HttpMethod.GET, path, fixtures.ownerA().token(), null);
        assertThat(response.getStatusCode()).as(path).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().at("/data/content")).as(path).isEmpty();
    }

    private static void assertError(ResponseEntity<JsonNode> response, HttpStatus status, String code, String context) {
        assertThat(response.getStatusCode()).as(context).isEqualTo(status);
        assertThat(response.getBody().at("/error/code").asText()).as(context).isEqualTo(code);
    }

    private String createApiKey(TenantScope project, User actor, Map<String, Object> request) {
        ResponseEntity<JsonNode> created = exchangeInProject(project.projectId(), HttpMethod.POST,
                "/api/v1/api-keys", actor.token(), request);
        assertThat(created.getStatusCode()).as("create api key in project %d", project.projectId())
                .isEqualTo(HttpStatus.CREATED);
        return created.getBody().at("/data/token").asText();
    }

    private void verifyReadKeyIsolation(String key, long spoofedHeaderProjectId, ProjectData keyProject,
                                        ProjectData otherProject) {
        ResponseEntity<JsonNode> logs = exchangeInProject(spoofedHeaderProjectId, HttpMethod.GET,
                "/api/v1/logs", key, null);
        assertThat(logs.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(logs.getBody().toString()).contains(keyProject.marker()).doesNotContain(otherProject.marker());

        assertThat(exchangeInProject(spoofedHeaderProjectId, HttpMethod.GET,
                "/api/v1/logs/" + otherProject.entry(), key, null).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(exchangeInProject(spoofedHeaderProjectId, HttpMethod.GET,
                "/api/v1/logs/groups/" + otherProject.group(), key, null).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        ResponseEntity<JsonNode> alarms = exchangeInProject(spoofedHeaderProjectId, HttpMethod.GET,
                "/api/v1/alarms", key, null);
        assertThat(alarms.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(alarms.getBody().toString()).contains(keyProject.marker()).doesNotContain(otherProject.marker());

        assertThat(exchangeInProject(spoofedHeaderProjectId, HttpMethod.GET,
                "/api/v1/alarms/rules/" + otherProject.rule(), key, null).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    private void awaitStoredInOnlyProject(String marker, long expectedProjectId, long forbiddenProjectId) {
        await().atMost(TIMEOUT).until(() -> owner.queryForObject(
                "select count(*) from log_entries where project_id = ? and message like ?",
                Long.class, expectedProjectId, "%" + marker + "%") == 1L);
        assertThat(owner.queryForObject(
                "select count(*) from log_entries where project_id = ? and message like ?",
                Long.class, forbiddenProjectId, "%" + marker + "%"))
                .as("ingested entry '%s' must not appear in project %d", marker, forbiddenProjectId)
                .isZero();
    }

    private static Map<String, Object> otlpJsonPayload(String marker) {
        long nanos = Instant.now().toEpochMilli() * 1_000_000L;
        return Map.of("resourceLogs", List.of(Map.of(
                "resource", Map.of("attributes", List.of(Map.of("key", "service.name",
                        "value", Map.of("stringValue", "tenant-otlp")))),
                "scopeLogs", List.of(Map.of("logRecords", List.of(Map.of(
                        "timeUnixNano", Long.toString(nanos),
                        "severityNumber", 17,
                        "body", Map.of("stringValue", marker))))))));
    }

    private ResponseEntity<byte[]> sendOtlpProtobuf(long spoofedHeaderProjectId, String apiKey, String marker) {
        long nanos = Instant.now().toEpochMilli() * 1_000_000L;
        ExportLogsServiceRequest export = ExportLogsServiceRequest.newBuilder()
                .addResourceLogs(ResourceLogs.newBuilder()
                        .setResource(Resource.newBuilder().addAttributes(KeyValue.newBuilder()
                                .setKey("service.name").setValue(AnyValue.newBuilder().setStringValue("tenant-proto"))))
                        .addScopeLogs(ScopeLogs.newBuilder().addLogRecords(LogRecord.newBuilder()
                                .setTimeUnixNano(nanos)
                                .setSeverityNumber(SeverityNumber.SEVERITY_NUMBER_ERROR)
                                .setBody(AnyValue.newBuilder().setStringValue(marker)))))
                .build();
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-FaultLens-Project", Long.toString(spoofedHeaderProjectId));
        headers.setBearerAuth(apiKey);
        headers.setContentType(MediaType.parseMediaType("application/x-protobuf"));
        return rest.exchange("/v1/logs", HttpMethod.POST, new HttpEntity<>(export.toByteArray(), headers), byte[].class);
    }

    private static Map<String, Object> deploymentPayload(String serviceName) {
        return Map.of("service_name", serviceName, "version", "1.0.0", "environment", "PRODUCTION",
                "deployed_at", Instant.now().toString(), "deployed_by", "ci");
    }

    private void sendError(ProjectSource source, String marker) throws Exception {
        String message = "java.lang.IllegalStateException: " + marker + "\n\tat com.example." + marker + ".run(X.java:1)";
        producer.send(fromSource(source, LogEventDto.builder()
                .id(UUID.randomUUID().toString()).source("it").serviceName("live").severity(Severity.ERROR)
                .message(message).rawLine(message).timestamp(Instant.now()).build())).get(10, TimeUnit.SECONDS);
    }
}
