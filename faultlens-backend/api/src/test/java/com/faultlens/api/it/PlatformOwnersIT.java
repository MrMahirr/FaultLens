package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;

/** V46 (P11 / 22): the limits in the system settings, platform_owners and deploy/super-owner.sh. */
class PlatformOwnersIT extends AbstractIntegrationTest {
    private static final String SCRIPT = "/tmp/super-owner.sh";
    private static final Map<String, String> DEFAULTS = Map.of(
            "quota_personal_daily_lines", "100000", "quota_personal_projects", "3",
            "quota_personal_members", "5", "quota_personal_sources", "5",
            "quota_company_daily_lines", "1000000", "quota_company_projects", "20",
            "quota_company_members", "50", "quota_company_sources", "50");

    private final JdbcTemplate owner = ownerJdbc();

    @AfterEach
    void cleanUp() {
        owner.update("DELETE FROM users WHERE username LIKE 'owner-it-%'"); // takes the platform_owners rows along
    }

    @Test
    void tableIsEmptyAfterMigration() {
        assertThat(owner.queryForObject("SELECT count(*) FROM platform_owners", Long.class)).isZero();
    }

    @Test
    void applicationRoleMayOnlyRead() throws SQLException {
        try (Connection connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), APP_ROLE, APP_ROLE_PASSWORD);
             Statement statement = connection.createStatement()) {
            assertThat(statement.executeQuery("SELECT count(*) FROM platform_owners").next()).isTrue();
            for (String sql : List.of("INSERT INTO platform_owners (user_id) VALUES (1)",
                    "UPDATE platform_owners SET note = 'x'", "DELETE FROM platform_owners")) {
                assertThatThrownBy(() -> statement.execute(sql)).as(sql).hasMessageContaining("permission denied");
            }
        }
    }

    @Test
    void limitsHaveTheirDefaults() {
        DEFAULTS.forEach((column, value) -> {
            String stored = owner.queryForObject("SELECT column_default FROM information_schema.columns "
                    + "WHERE table_name = 'system_settings' AND column_name = ?", String.class, column);
            assertThat(stored).as(column).isEqualTo(value);
        });
    }

    @Test
    void settingsChangeTheLimitsAndRefuseZero() {
        JsonNode before = currentSettings();
        int projects = before.at("/quotas/personal/projects").asInt();
        try {
            ResponseEntity<JsonNode> changed = save(before, Map.of("personal", Map.of("projects", projects + 1)));
            assertThat(changed.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(changed.getBody().at("/data/quotas/personal/projects").asInt()).isEqualTo(projects + 1);
            assertThat(changed.getBody().at("/data/quotas/personal/members").asInt())
                    .isEqualTo(before.at("/quotas/personal/members").asInt());

            assertThat(save(before, Map.of("company", Map.of("sources", 0))).getStatusCode())
                    .isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT);
        } finally {
            save(before, Map.of("personal", Map.of("projects", projects)));
        }
    }

    /** A save that names no limits, while another one changes a limit: the changed limit stays. */
    @Test
    void parallelSavesKeepALimitTheOtherOneChanged() throws Exception {
        JsonNode before = currentSettings();
        int projects = before.at("/quotas/personal/projects").asInt();
        try (Connection other = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement statement = other.createStatement()) {
            other.setAutoCommit(false);
            statement.execute("UPDATE system_settings SET quota_personal_projects = " + (projects + 7));
            CompletableFuture<ResponseEntity<JsonNode>> save = CompletableFuture.supplyAsync(() -> save(before, Map.of()));
            await().atMost(Duration.ofSeconds(10)).until(() -> owner.queryForObject(
                    "SELECT count(*) > 0 FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND query ILIKE '%system_settings%'",
                    Boolean.class));
            other.commit();

            assertThat(save.get(10, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(currentSettings().at("/quotas/personal/projects").asInt()).isEqualTo(projects + 7);
        } finally {
            save(before, Map.of("personal", Map.of("projects", projects)));
        }
    }

    @Test
    void scriptGrantsAndRevokes() throws Exception {
        POSTGRES.copyFileToContainer(MountableFile.forHostPath(Path.of("..", "..", "deploy", "super-owner.sh")), SCRIPT);
        String name = "owner-it-" + UUID.randomUUID().toString().substring(0, 8);
        long verified = user(name, "now()");
        user(name + "-unverified", "NULL");

        assertThat(script("grant", name.toUpperCase()).getExitCode()).isZero();
        assertThat(owner.queryForObject("SELECT count(*) FROM platform_owners WHERE user_id = ?", Long.class, verified))
                .isEqualTo(1);
        assertThat(script("list").getStdout()).contains(name);
        assertThat(script("grant", name).getExitCode()).isEqualTo(1);

        ExecResult unverified = script("grant", name + "-unverified");
        assertThat(unverified.getExitCode()).isEqualTo(1);
        assertThat(unverified.getStderr()).contains("not verified");
        assertThat(script("grant", "x' OR '1'='1").getExitCode()).isEqualTo(1);
        assertThat(owner.queryForObject("SELECT count(*) FROM platform_owners", Long.class)).isEqualTo(1);
        assertThat(script("grant").getExitCode()).isEqualTo(2);

        assertThat(script("revoke", name).getExitCode()).isZero();
        assertThat(script("revoke", name).getExitCode()).isEqualTo(1);
        assertThat(owner.queryForObject("SELECT count(*) FROM platform_owners", Long.class)).isZero();
    }

    private long user(String username, String emailVerifiedAt) {
        return owner.queryForObject("INSERT INTO users (username, email, role, created_at, activated_at, email_verified_at) "
                + "VALUES (?, ?, 'VIEWER', now(), now(), " + emailVerifiedAt + ") RETURNING id", Long.class,
                username, username + "@example.com");
    }

    private JsonNode currentSettings() {
        return exchange(HttpMethod.GET, "/api/v1/platform/settings", adminToken(), null).getBody().at("/data");
    }

    /** Saves the limits; everything else stays as it was in {@code before}. */
    private ResponseEntity<JsonNode> save(JsonNode before, Map<String, Object> quotas) {
        return exchange(HttpMethod.PUT, "/api/v1/platform/settings", adminToken(), Map.of(
                "log_retention_days", before.at("/log_retention_days").asInt(),
                "default_engine", before.at("/default_engine").asString(),
                "language", before.at("/language").asString(),
                "quotas", quotas));
    }

    /** Runs the script in the database container as its owner, over the local socket. */
    private static ExecResult script(String... arguments) throws Exception {
        String[] command = new String[arguments.length + 5];
        command[0] = "env";
        command[1] = "PGUSER=" + POSTGRES.getUsername();
        command[2] = "PGDATABASE=" + POSTGRES.getDatabaseName();
        command[3] = "sh";
        command[4] = SCRIPT;
        System.arraycopy(arguments, 0, command, 5, arguments.length);
        return POSTGRES.execInContainer(command);
    }
}
