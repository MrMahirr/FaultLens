package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.faultlens.api.it.TenantFixture.User;
import com.faultlens.api.security.JwtService;
import com.faultlens.collector.service.CollectorOrchestrator;
import com.faultlens.common.tenant.TenantScope;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * P11 / 6 acceptance: every request of a user works in the project of its header, with the role of
 * the membership; API keys work in their own project.
 */
class TenantFilterIT extends AbstractIntegrationTest {
    private static final String HEADER = "X-FaultLens-Project";

    private final JdbcTemplate jdbc = ownerJdbc();
    @Autowired
    private JwtService jwt;
    @Autowired
    private CollectorOrchestrator collector;

    private TenantFixture tenants;
    private TenantScope project;
    private User owner;

    @BeforeEach
    void setUp() {
        tenants = new TenantFixture(jdbc, jwt);
        long workspace = tenants.workspace();
        project = tenants.project(workspace);
        owner = tenants.workspaceMember(workspace, "OWNER");
    }

    @AfterEach
    void cleanUp() {
        tenants.cleanUp();
    }

    private ResponseEntity<JsonNode> sources(String project, User user) {
        return exchangeWithProjectHeader(project, HttpMethod.GET, "/api/v1/sources", user.token(), null);
    }

    private ResponseEntity<JsonNode> createSource(TenantScope target, User user) {
        return exchangeInProject(target.projectId(), HttpMethod.POST, "/api/v1/sources", user.token(),
                Map.of("name", "tenant-it-" + UUID.randomUUID(), "type", "HTTP", "config", "{}", "enabled", false));
    }

    private static void assertError(ResponseEntity<JsonNode> response, HttpStatus status, String code) {
        assertThat(response.getStatusCode()).isEqualTo(status);
        assertThat(response.getBody().at("/error/code").asText()).isEqualTo(code);
        assertThat(response.getBody().propertyNames())
                .containsExactlyInAnyOrderElementsOf(ApiContractIT.ERROR_ENVELOPE);
    }

    private void assertStoredIn(TenantScope expected, String table, long id) {
        assertThat(jdbc.queryForMap("SELECT workspace_id, project_id FROM " + table + " WHERE id = ?", id))
                .as("%s %d", table, id)
                .isEqualTo(Map.of("workspace_id", expected.workspaceId(), "project_id", expected.projectId()));
    }

    private static long id(ResponseEntity<JsonNode> response, HttpStatus expected, String pointer) {
        assertThat(response.getStatusCode()).as("%s", response.getBody()).isEqualTo(expected);
        return response.getBody().at(pointer).asLong();
    }

    @Test
    void aMissingOrMalformedProjectIsABadRequest() {
        for (String value : new String[] {null, "", "abc", "0", "-1", "1.5", "99999999999999999999", "1,2"}) {
            assertError(sources(value, owner), HttpStatus.BAD_REQUEST, "PROJECT_REQUIRED");
        }
        assertThat(sources(Long.toString(project.projectId()), owner).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void aForeignProjectLooksExactlyLikeAnUnknownOne() {
        TenantScope foreign = tenants.project(tenants.workspace());

        ResponseEntity<JsonNode> existing = sources(Long.toString(foreign.projectId()), owner);
        ResponseEntity<JsonNode> unknown = sources(Long.toString(Long.MAX_VALUE), owner);

        assertError(existing, HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND");
        assertError(unknown, HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND");
        assertThat(withoutTimestamp(existing)).isEqualTo(withoutTimestamp(unknown));
    }

    private static JsonNode withoutTimestamp(ResponseEntity<JsonNode> response) {
        ((ObjectNode) response.getBody().at("/error")).remove("timestamp");
        return response.getBody();
    }

    @Test
    void withoutATokenTheAnswerStaysUnauthorized() {
        for (String value : new String[] {null, "abc", Long.toString(project.projectId())}) {
            assertThat(exchangeWithProjectHeader(value, HttpMethod.GET, "/api/v1/sources", null, null).getStatusCode())
                    .isEqualTo(HttpStatus.UNAUTHORIZED);
        }
    }

    @Test
    void theMembershipsRoleDecidesInsideTheProject() {
        User viewer = tenants.user("ADMIN"); // the token says ADMIN, the project says VIEWER
        tenants.joinProject(viewer, project, "VIEWER");
        User editor = tenants.projectMember(project, "EDITOR");

        assertThat(sources(Long.toString(project.projectId()), viewer).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertError(createSource(project, viewer), HttpStatus.FORBIDDEN, "ACCESS_DENIED");
        id(createSource(project, editor), HttpStatus.CREATED, "/data/id");
    }

    @Test
    void aWorkspaceOwnerIsAdminInTheProjectButNotOnThePlatform() {
        long source = id(createSource(project, owner), HttpStatus.CREATED, "/data/id");
        // Deleting a source needs ADMIN.
        assertThat(exchangeInProject(project.projectId(), HttpMethod.DELETE, "/api/v1/sources/" + source,
                owner.token(), null).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        // The header must not lend the project role to the platform's endpoints.
        assertError(exchangeInProject(project.projectId(), HttpMethod.GET, "/api/v1/platform/users", owner.token(), null),
                HttpStatus.FORBIDDEN, "ACCESS_DENIED");
        assertError(exchangeInProject(project.projectId(), HttpMethod.PUT, "/api/v1/platform/settings", owner.token(),
                Map.of("log_retention_days", 30, "default_engine", "rule", "language", "tr")), HttpStatus.FORBIDDEN, "ACCESS_DENIED");
    }

    @Test
    void aPlatformAdminWithoutAMembershipFindsNoProject() {
        User platformAdmin = tenants.user("ADMIN");

        assertError(sources(Long.toString(project.projectId()), platformAdmin),
                HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND");
        assertThat(get("/api/v1/platform/users", platformAdmin.token()).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void aRemovedMemberLosesAccessWithTheNextRequest() {
        User member = tenants.projectMember(project, "EDITOR");
        String header = Long.toString(project.projectId());
        assertThat(sources(header, member).getStatusCode()).isEqualTo(HttpStatus.OK);

        tenants.removeFromProject(member, project);

        assertError(sources(header, member), HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND");
    }

    @Test
    void theScopeDoesNotReachTheNextRequest() {
        TenantScope second = tenants.project(project.workspaceId());
        for (int round = 0; round < 5; round++) {
            assertStoredIn(project, "log_sources", id(createSource(project, owner), HttpStatus.CREATED, "/data/id"));
            assertStoredIn(second, "log_sources", id(createSource(second, owner), HttpStatus.CREATED, "/data/id"));
            assertError(sources(null, owner), HttpStatus.BAD_REQUEST, "PROJECT_REQUIRED");
        }
    }

    @Test
    void newRowsBelongToTheProjectOfTheRequest() {
        // Ids in the body are not a way to choose a project.
        long source = id(exchangeInProject(project.projectId(), HttpMethod.POST, "/api/v1/sources", owner.token(),
                Map.of("name", "tenant-it-" + UUID.randomUUID(), "type", "HTTP", "config", "{}", "enabled", false,
                        "workspace_id", 1, "project_id", 1, "workspaceId", 1, "projectId", 1)),
                HttpStatus.CREATED, "/data/id");
        assertStoredIn(project, "log_sources", source);

        assertStoredIn(project, "alarm_rules", id(exchangeInProject(project.projectId(), HttpMethod.POST,
                "/api/v1/alarms/rules", owner.token(), Map.of("name", "r", "type", "NEW_GROUP", "severity", "ERROR")),
                HttpStatus.CREATED, "/data/id"));
        assertStoredIn(project, "deployments", id(exchangeInProject(project.projectId(), HttpMethod.POST,
                "/api/v1/deployments", owner.token(), deployment()), HttpStatus.OK, "/data/id"));
        assertStoredIn(project, "api_keys", id(exchangeInProject(project.projectId(), HttpMethod.POST,
                "/api/v1/api-keys", owner.token(), Map.of("name", "k", "scopes", List.of("logs:read"))),
                HttpStatus.CREATED, "/data/key/id"));
    }

    private static Map<String, Object> deployment() {
        return Map.of("service_name", "orders", "version", "1.0.0", "environment", "PRODUCTION",
                "deployed_at", Instant.now().toString(), "deployed_by", "ci");
    }

    private String createKey(Map<String, Object> request) {
        ResponseEntity<JsonNode> created = exchangeInProject(project.projectId(), HttpMethod.POST, "/api/v1/api-keys",
                owner.token(), request);
        id(created, HttpStatus.CREATED, "/data/key/id");
        return created.getBody().at("/data/token").asText();
    }

    @Test
    void anApiKeyStaysInItsProjectWhateverElseIsSent() throws Exception {
        String key = createKey(Map.of("name", "ci", "scopes", List.of("deployments:write")));

        for (String header : new String[] {null, "abc", Long.toString(DEFAULT_PROJECT)}) {
            assertStoredIn(project, "deployments", id(exchangeWithProjectHeader(header, HttpMethod.POST,
                    "/api/v1/deployments", key, deployment()), HttpStatus.OK, "/data/id"));
        }

        // With a user token of another project on top, the key still decides.
        HttpResponse<String> both = send(raw("/api/v1/deployments")
                .header("X-FaultLens-Key", key)
                .header("Authorization", "Bearer " + adminToken())
                .header(HEADER, Long.toString(DEFAULT_PROJECT))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("""
                        {"service_name":"both","version":"1","environment":"PRODUCTION","deployed_at":"%s"}"""
                        .formatted(Instant.now()))));
        assertThat(both.statusCode()).as(both.body()).isEqualTo(200);
        assertThat(jdbc.queryForList("SELECT project_id FROM deployments WHERE service_name = 'both'", Long.class))
                .containsOnly(project.projectId());
    }

    @Test
    void anIngestKeyWorksOnlyWithASourceOfItsOwnProject() {
        TenantScope second = tenants.project(project.workspaceId());
        long foreignSource = id(createSource(second, owner), HttpStatus.CREATED, "/data/id");
        ResponseEntity<JsonNode> refused = exchangeInProject(project.projectId(), HttpMethod.POST, "/api/v1/api-keys",
                owner.token(), Map.of("name", "k", "scopes", List.of("logs:ingest"), "source_id", foreignSource));
        assertThat(refused.getBody().at("/error/code").asText()).isEqualTo("SOURCE_NOT_FOUND");

        long source = id(exchangeInProject(project.projectId(), HttpMethod.POST, "/api/v1/sources", owner.token(),
                Map.of("name", "tenant-it-" + UUID.randomUUID(), "type", "HTTP", "config", "{}", "enabled", true)),
                HttpStatus.CREATED, "/data/id");
        String key = createKey(Map.of("name", "k", "scopes", List.of("logs:ingest"), "source_id", source));
        List<Map<String, String>> logs = List.of(Map.of("message", "tenant ingest"));
        assertThat(exchangeWithProjectHeader("1", HttpMethod.POST, "/api/v1/ingest/logs", key, logs).getStatusCode())
                .isEqualTo(HttpStatus.ACCEPTED);
        // Otherwise written when the JVM exits, where it waits for the already stopped database.
        collector.flushLastSeen();

        jdbc.update("UPDATE log_sources SET project_id = ? WHERE id = ?", second.projectId(), source);

        assertError(exchange(HttpMethod.POST, "/api/v1/ingest/logs", key, logs),
                HttpStatus.FORBIDDEN, "API_KEY_NO_SOURCE");
    }

    @Test
    void unusualSpellingsOfAPathDoNotAvoidTheCheck() throws Exception {
        // Platform admin, member nowhere: no spelling may open a project endpoint. (401: Spring
        // Security's firewall refuses the path before anyone is signed in.)
        User platformAdmin = tenants.user("ADMIN");
        for (String path : new String[] {"/api/v1/sources/", "/api/v1//sources", "//api/v1/sources", "/API/v1/sources",
                "/api/v1/SOURCES", "/api/v1/%73ources", "/api/v1/sources%2F", "/api/v1/sources;x=1",
                "/api/v1/platform/users/../sources", "/api/v1/platform/users/%2e%2e/sources",
                "/api/v1/platform/users/..;/sources", "/api/v1/platform/users%2F..%2Fsources", "/api/v1/auth/%252e%252e/sources", "/ws/../api/v1/sources",
                "/actuator/..%2fapi/v1/sources"}) {
            HttpResponse<String> response = send(raw(path).header("Authorization", "Bearer " + platformAdmin.token()));
            assertThat(response.statusCode()).as("%s: %s", path, response.body()).isIn(400, 401, 404);
        }
        // An encoded letter is the same path, and is recognised as such.
        assertThat(send(raw("/api/v1/%73ources").header("Authorization", "Bearer " + platformAdmin.token())).body())
                .contains("PROJECT_REQUIRED");

        // Workspace owner, ADMIN in the project only: no spelling may open the user administration.
        for (String path : new String[] {"/api/v1/platform/users/", "/api/v1/platform//users", "//api/v1/platform/users",
                "/API/v1/platform/users", "/api/v1/platform/%75sers", "/api/v1/sources/../platform/users",
                "/api/v1/sources/%2e%2e/platform/users", "/api/v1/platform/users;x=1"}) {
            HttpResponse<String> response = send(raw(path).header("Authorization", "Bearer " + owner.token())
                    .header(HEADER, Long.toString(project.projectId())));
            assertThat(response.statusCode()).as("%s: %s", path, response.body()).isIn(400, 401, 403, 404);
        }
    }

    @Test
    void browsersMaySendTheProjectHeader() throws Exception {
        HttpResponse<String> preflight = send(raw("/api/v1/sources")
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                .header("Origin", "http://localhost:3000")
                .header("Access-Control-Request-Method", "GET")
                .header("Access-Control-Request-Headers", "authorization,x-faultlens-project"));

        assertThat(preflight.statusCode()).isEqualTo(200);
        assertThat(preflight.headers().firstValue("Access-Control-Allow-Headers").orElse("").toLowerCase())
                .contains("x-faultlens-project");
    }

    /** A plain client: the path must arrive exactly as written. */
    private HttpRequest.Builder raw(String path) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
    }

    private static HttpResponse<String> send(HttpRequest.Builder request) throws IOException, InterruptedException {
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
    }
}
