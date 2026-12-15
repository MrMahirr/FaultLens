package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.faultlens.api.it.TenantFixture.User;
import com.faultlens.api.security.JwtService;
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

/**
 * The platform's own endpoints (P11 / 11): accounts and system settings are for platform admins, and a
 * role in a workspace, however high, does not make one.
 */
class PlatformAccessIT extends AbstractIntegrationTest {
    private static final Map<String, Object> SETTINGS =
            Map.of("log_retention_days", 30, "default_engine", "rule", "language", "tr");

    @Autowired
    private JwtService jwt;

    private TenantFixture tenants;

    @BeforeEach
    void setUp() {
        tenants = new TenantFixture(ownerJdbc(), jwt);
    }

    @AfterEach
    void cleanUp() {
        tenants.cleanUp();
    }

    @Test
    void onlyPlatformAdminsManageUsersAndSystemSettings() {
        User workspaceOwner = tenants.workspaceMember(tenants.workspace(), "OWNER");
        User editor = tenants.user("EDITOR");
        User viewer = tenants.user("VIEWER");

        for (User user : List.of(workspaceOwner, editor, viewer)) {
            assertForbidden(exchange(HttpMethod.GET, "/api/v1/platform/users", user.token(), null), user);
            assertForbidden(exchange(HttpMethod.GET, "/api/v1/platform/settings", user.token(), null), user);
            assertForbidden(exchange(HttpMethod.PUT, "/api/v1/platform/settings", user.token(), SETTINGS), user);
        }
        assertThat(exchange(HttpMethod.GET, "/api/v1/platform/users", adminToken(), null).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(exchange(HttpMethod.GET, "/api/v1/platform/settings", adminToken(), null).getBody()
                .at("/data").propertyNames()).contains("log_retention_days", "default_engine", "language", "ai_available");
        assertThat(exchange(HttpMethod.PUT, "/api/v1/platform/settings", adminToken(), SETTINGS).getStatusCode())
                .isEqualTo(HttpStatus.OK);
    }

    @Test
    void theOldPathsAreGone() {
        for (String path : List.of("/api/v1/users", "/api/v1/settings/system")) {
            ResponseEntity<JsonNode> response = exchange(HttpMethod.GET, path, adminToken(), null);
            assertThat(response.getStatusCode()).as(path).isIn(HttpStatus.NOT_FOUND, HttpStatus.BAD_REQUEST);
        }
    }

    @Test
    void everySignedInUserReadsTheDefaultLanguageAndNothingElseOfTheSettings() {
        User viewer = tenants.user("VIEWER");

        ResponseEntity<JsonNode> response = exchange(HttpMethod.GET, "/api/v1/settings/language", viewer.token(), null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().at("/data").propertyNames()).containsExactly("language");
        assertThat(exchange(HttpMethod.GET, "/api/v1/settings/language", null, null).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    private static void assertForbidden(ResponseEntity<JsonNode> response, User user) {
        assertThat(response.getStatusCode()).as(user.username()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(response.getBody().at("/error/code").asText()).isEqualTo("ACCESS_DENIED");
    }
}
