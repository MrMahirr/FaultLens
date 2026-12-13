package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.faultlens.common.dto.LogEventDto;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.common.tenant.TenantScope;
import jakarta.persistence.EntityManager;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Base class for *IT tests: the whole application (collector, processor, analyzer, api) on a
 * random port, against real PostgreSQL, Kafka (KRaft) and Redis containers — the same images as
 * docker-compose.yml.
 *
 * <p>Containers are started once per JVM and shared by every IT class (the Spring context is
 * cached too), so tests must not assume an empty database: scope assertions to the data a test
 * created itself.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@ActiveProfiles("test")
public abstract class AbstractIntegrationTest {
    /** Matches application-test.yml; the first login must replace it. */
    protected static final String ADMIN_INITIAL_PASSWORD = "it-initial-pass-1";
    /** Password set by {@link #adminToken()} after the forced first-login change. */
    protected static final String ADMIN_PASSWORD = "it-admin-pass-2";

    /** The project every existing installation starts with; its id is fixed by V27. */
    protected static final long DEFAULT_PROJECT = 1L;
    /**
     * Paths on which nobody sends a project: those that work without one, and ingest, where the API
     * key brings it. Written out here instead of asking the production class:
     * a path that wrongly starts to need a project must fail the ITs.
     */
    private static final List<String> PATHS_WITHOUT_PROJECT = List.of(
            "/api/v1/auth/", "/api/v1/users", "/api/v1/settings/", "/actuator/", "/livez", "/readyz", "/v3/api-docs",
            "/api/v1/ingest/", "/v1/logs");

    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:18-alpine");
    static final KafkaContainer KAFKA = new KafkaContainer(DockerImageName.parse("apache/kafka:4.4.0"));
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:8.10-alpine").withExposedPorts(6379);

    private static String adminToken;

    static {
        POSTGRES.start();
        KAFKA.start();
        REDIS.start();
    }

    @DynamicPropertySource
    static void containerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
    }

    @LocalServerPort
    protected int port;

    @Autowired
    protected TestRestTemplate rest;

    @Autowired
    private JdbcTemplate tenantJdbc;

    @Autowired
    private EntityManager entityManager;

    /**
     * Returns an unrestricted admin token. On first use it performs the real first-login flow:
     * login with the initial password (restricted token) → change password → fresh token.
     */
    protected String adminToken() {
        if (adminToken != null) {
            return adminToken;
        }
        ResponseEntity<JsonNode> login = login("admin", ADMIN_PASSWORD);
        if (login.getStatusCode() != HttpStatus.OK) {
            login = login("admin", ADMIN_INITIAL_PASSWORD);
            assertThat(login.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(login.getBody().at("/data/must_change_password").asBoolean()).isTrue();
            String restricted = login.getBody().at("/data/token").asText();

            login = exchange(HttpMethod.PUT, "/api/v1/auth/password", restricted,
                    Map.of("current_password", ADMIN_INITIAL_PASSWORD, "new_password", ADMIN_PASSWORD));
            assertThat(login.getStatusCode()).isEqualTo(HttpStatus.OK);
        }
        assertThat(login.getBody().at("/data/must_change_password").asBoolean()).isFalse();
        adminToken = login.getBody().at("/data/token").asText();
        return adminToken;
    }

    protected ResponseEntity<JsonNode> login(String username, String password) {
        return exchange(HttpMethod.POST, "/api/v1/auth/login", null,
                Map.of("username", username, "password", password));
    }

    protected ResponseEntity<JsonNode> get(String path, String token) {
        return exchange(HttpMethod.GET, path, token, null);
    }

    /** Sends the request as the UI does: in the default project wherever a project is needed. */
    protected ResponseEntity<JsonNode> exchange(HttpMethod method, String path, String token, Object body) {
        boolean withoutProject = PATHS_WITHOUT_PROJECT.stream().anyMatch(path::startsWith);
        return exchangeWithProjectHeader(withoutProject ? null : Long.toString(DEFAULT_PROJECT), method, path, token, body);
    }

    protected ResponseEntity<JsonNode> exchangeInProject(long projectId, HttpMethod method, String path, String token,
                                                         Object body) {
        return exchangeWithProjectHeader(Long.toString(projectId), method, path, token, body);
    }

    /** {@code project} is the raw header value; null sends no header. */
    protected ResponseEntity<JsonNode> exchangeWithProjectHeader(String project, HttpMethod method, String path,
                                                                 String token, Object body) {
        HttpHeaders headers = new HttpHeaders();
        if (project != null) {
            headers.set("X-FaultLens-Project", project);
        }
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (token != null) {
            headers.setBearerAuth(token);
        }
        return rest.exchange(path, method, new HttpEntity<>(body, headers), JsonNode.class);
    }

    /** Creates a real source through the public API and returns the tenant persisted on it. */
    protected ProjectSource createProjectSource() {
        ResponseEntity<JsonNode> response = exchange(HttpMethod.POST, "/api/v1/sources", adminToken(),
                Map.of("name", "pipeline-it-" + UUID.randomUUID(), "type", "HTTP", "config", "{}", "enabled", true));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long sourceId = response.getBody().at("/data/id").asLong();
        Long workspaceId = tenantJdbc.queryForObject("select workspace_id from log_sources where id = ?", Long.class, sourceId);
        Long projectId = tenantJdbc.queryForObject("select project_id from log_sources where id = ?", Long.class, sourceId);
        return new ProjectSource(sourceId, new TenantScope(workspaceId, projectId, false));
    }

    /** Binds the project's scope while a test calls a processor service directly. */
    protected <T> T inSourceScope(ProjectSource source, Supplier<T> work) {
        return TenantContext.runAs(source.scope().workspaceId(), source.scope().projectId(), work);
    }

    /** Adds trusted source identity exactly as collector and ingest boundaries do. */
    protected LogEventDto fromSource(ProjectSource source, LogEventDto event) {
        event.setWorkspaceId(source.scope().workspaceId());
        event.setProjectId(source.scope().projectId());
        Map<String, String> labels = event.getLabels() == null ? new HashMap<>() : new HashMap<>(event.getLabels());
        labels.put("sourceId", Long.toString(source.sourceId()));
        event.setLabels(labels);
        return event;
    }

    /**
     * The stored rows of all projects. The repositories cannot read them without a project, and a
     * test has to find its rows wherever they ended up.
     */
    protected <T> List<T> allRows(Class<T> entity) {
        return entityManager.createQuery("select e from " + entity.getSimpleName() + " e", entity).getResultList();
    }

    /** The stored row with this id, whichever project it is in. */
    protected <T> Optional<T> row(Class<T> entity, Long id) {
        return Optional.ofNullable(entityManager.find(entity, id));
    }

    protected record ProjectSource(long sourceId, TenantScope scope) {
    }
}
