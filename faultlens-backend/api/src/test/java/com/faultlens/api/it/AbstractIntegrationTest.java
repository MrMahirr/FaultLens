package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.faultlens.collector.model.LogSource;
import com.faultlens.common.dto.LogEventDto;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.common.tenant.TenantScope;
import com.faultlens.processor.model.LogEntry;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Table;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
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
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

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
            "/api/v1/auth/", "/api/v1/account/", "/api/v1/platform", "/api/v1/projects", "/api/v1/workspaces", "/api/v1/invitations/", "/api/v1/settings/", "/actuator/", "/livez", "/readyz", "/v3/api-docs",
            "/api/v1/ingest/", "/v1/logs");

    /** Awkward on purpose: the role script has to quote it. */
    static final String APP_ROLE_PASSWORD = "it's a \"test\" \\ $1 password";
    static final String APP_ROLE = "faultlens_app";

    /**
     * The application connects as the restricted role, created by the script of a real installation;
     * its user "test" is the schema owner (and superuser) for migrations and for {@link #ownerJdbc()}.
     */
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:18-alpine")
            .withEnv("FAULTLENS_APP_PASSWORD", APP_ROLE_PASSWORD)
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("..", "..", "deploy", "postgres", "01-app-role.sh"), 0755),
                    "/docker-entrypoint-initdb.d/01-app-role.sh");
    static final KafkaContainer KAFKA = new KafkaContainer(DockerImageName.parse("apache/kafka:4.4.0"));
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:8.10-alpine").withExposedPorts(6379);

    private static final JdbcTemplate OWNER;
    private static final RowMapper<TenantScope> SCOPE = (rs, row) -> new TenantScope(rs.getLong(1), rs.getLong(2), false);

    private static String adminToken;

    static {
        POSTGRES.start();
        KAFKA.start();
        REDIS.start();
        HikariDataSource owner = new HikariDataSource();
        owner.setJdbcUrl(POSTGRES.getJdbcUrl());
        owner.setUsername(POSTGRES.getUsername());
        owner.setPassword(POSTGRES.getPassword());
        owner.setPoolName("it-owner");
        owner.setMaximumPoolSize(4);
        owner.setMinimumIdle(0);
        OWNER = new JdbcTemplate(owner);
    }

    /**
     * SQL as the schema owner, on a connection of the tests' own: sees and changes the rows of all
     * projects. To arrange data and to look at what is really stored; what the application itself may
     * do has to be tested through its own beans.
     */
    protected static JdbcTemplate ownerJdbc() {
        return OWNER;
    }

    @DynamicPropertySource
    static void containerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", () -> APP_ROLE);
        registry.add("spring.datasource.password", () -> APP_ROLE_PASSWORD);
        registry.add("faultlens.datasource.maintenance.username", POSTGRES::getUsername);
        registry.add("faultlens.datasource.maintenance.password", POSTGRES::getPassword);
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
    }

    @LocalServerPort
    protected int port;

    @Autowired
    protected TestRestTemplate rest;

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
        return new ProjectSource(sourceId, scopeOf(LogSource.class, sourceId).orElseThrow());
    }

    /** Binds the project's scope while a test calls a processor service directly. */
    protected <T> T inSourceScope(ProjectSource source, Supplier<T> work) {
        return TenantContext.runAs(source.scope().workspaceId(), source.scope().projectId(), work);
    }

    /**
     * The plan of {@code query} for the application's role in the default project, after
     * {@code arrange} has added enough rows for the planner to have a reason to choose. Rolled back.
     */
    protected static String planAsApplication(String arrange, String query) {
        TransactionTemplate transaction = new TransactionTemplate(new DataSourceTransactionManager(OWNER.getDataSource()));
        return transaction.execute(status -> {
            status.setRollbackOnly();
            OWNER.execute(arrange);
            OWNER.execute("ANALYZE log_entries");
            OWNER.execute("SET LOCAL enable_seqscan = off"); // the question is whether an index can serve it
            OWNER.execute("SELECT set_config('app.workspace_id', '1', true), set_config('app.project_id', '" + DEFAULT_PROJECT + "', true)");
            OWNER.execute("SET LOCAL ROLE " + APP_ROLE);
            return String.join("\n", OWNER.queryForList("EXPLAIN " + query, String.class));
        });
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
        return OWNER.query("select distinct workspace_id, project_id from " + tableOf(entity), SCOPE).stream()
                .flatMap(scope -> TenantContext.runAs(scope.workspaceId(), scope.projectId(), () -> entityManager
                        .createQuery("select e from " + entity.getSimpleName() + " e", entity).getResultList()).stream())
                .toList();
    }

    /** The stored row with this id, whichever project it is in. */
    protected <T> Optional<T> row(Class<T> entity, Long id) {
        return scopeOf(entity, id).map(scope -> TenantContext.runAs(scope.workspaceId(), scope.projectId(),
                () -> entityManager.find(entity, id)));
    }

    /** Found as the owner; the entity is then read by the application's role in that project. */
    private static Optional<TenantScope> scopeOf(Class<?> entity, Long id) {
        return OWNER.query("select workspace_id, project_id from " + tableOf(entity) + " where id = ?", SCOPE, id)
                .stream().findFirst();
    }

    private static String tableOf(Class<?> entity) {
        return entity == LogEntry.class ? "log_entries" : entity.getAnnotation(Table.class).name();
    }

    protected record ProjectSource(long sourceId, TenantScope scope) {
    }
}
