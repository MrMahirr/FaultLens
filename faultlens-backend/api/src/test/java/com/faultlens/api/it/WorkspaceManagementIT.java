package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.faultlens.api.it.TenantFixture.ProjectData;
import com.faultlens.api.it.TenantFixture.User;
import com.faultlens.api.alarm.AlarmRuleLoader;
import com.faultlens.api.dto.ApiKeyDtos.CreateApiKeyRequest;
import com.faultlens.api.security.Actor;
import com.faultlens.api.security.JwtService;
import com.faultlens.api.service.AlarmRuleService;
import com.faultlens.api.service.ApiKeyService;
import com.faultlens.api.workspace.DefaultWorkspaceMembership;
import com.faultlens.api.dto.AlarmRuleDtos.AlarmRuleRequest;
import com.faultlens.api.model.AlarmRuleType;
import com.faultlens.common.enums.Severity;
import com.faultlens.collector.dto.LogSourceUpdateRequest;
import com.faultlens.collector.model.LogSource;
import com.faultlens.collector.repository.LogSourceRepository;
import com.faultlens.collector.service.LogSourceService;
import com.faultlens.common.enums.LogSourceType;
import com.faultlens.common.exception.ResourceNotFoundException;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.common.tenant.TenantScope;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

/**
 * Creating, renaming and deleting workspaces and projects (P11 / 11): slug rules, who may manage what,
 * the soft delete of a project and what it switches off. The calls run as the application's
 * restricted database role, so they also prove the grants of V34.
 */
class WorkspaceManagementIT extends AbstractIntegrationTest {
    private static final String CREATED = "wm-it-";

    @Autowired
    private JwtService jwt;
    @Autowired
    private ApiKeyService apiKeys;
    @Autowired
    private LogSourceRepository sources;
    @Autowired
    private LogSourceService sourceService;
    @Autowired
    private AlarmRuleService alarmRuleService;
    @Autowired
    private AlarmRuleLoader alarmRules;

    private final JdbcTemplate owner = ownerJdbc();
    private TenantFixture tenants;
    private long workspace;
    private TenantScope project;
    private User workspaceOwner;
    private User workspaceAdmin;
    private User editor;
    private User outsider;

    @BeforeEach
    void setUp() {
        tenants = new TenantFixture(owner, jwt);
        workspace = tenants.workspace();
        project = tenants.project(workspace);
        workspaceOwner = tenants.workspaceMember(workspace, "OWNER");
        workspaceAdmin = tenants.workspaceMember(workspace, "ADMIN");
        editor = tenants.projectMember(project, "EDITOR");
        outsider = tenants.workspaceMember(tenants.workspace(), "OWNER");
    }

    @AfterEach
    void cleanUp() {
        owner.update("DELETE FROM workspaces WHERE name LIKE ?", CREATED + "%");
        for (String table : TenantFixture.PROJECT_TABLES.reversed()) {
            owner.update("DELETE FROM " + table + " WHERE workspace_id = ?", workspace);
        }
        owner.update("DELETE FROM projects WHERE workspace_id = ?", workspace);
        tenants.cleanUp();
        owner.update("DELETE FROM workspaces WHERE id = ?", workspace);
    }

    /* ── Workspaces ─────────────────────────────────────────── */

    @Test
    void aPlatformAdminCreatesAWorkspaceAndBecomesItsOwner() {
        User newcomer = tenants.platformAdmin();
        String name = CREATED + UUID.randomUUID().toString().substring(0, 8);

        ResponseEntity<JsonNode> created = send(HttpMethod.POST, "/api/v1/workspaces", newcomer,
                Map.of("name", name, "slug", name));

        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode data = created.getBody().at("/data");
        assertThat(data.at("/slug").asText()).isEqualTo(name);
        assertThat(data.at("/type").asText()).isEqualTo("COMPANY");
        assertThat(data.at("/role").asText()).isEqualTo("OWNER");
        assertThat(data.at("/projects")).hasSize(1);
        assertThat(data.at("/projects/0/role").asText()).isEqualTo("ADMIN");
        assertThat(send(HttpMethod.GET, "/api/v1/workspaces", newcomer, null).getBody().at("/data")).hasSize(1);
    }

    @Test
    void everyoneElseIsRefusedUntilQuotasExist() {
        for (String role : List.of("EDITOR", "VIEWER")) {
            ResponseEntity<JsonNode> refused = send(HttpMethod.POST, "/api/v1/workspaces", tenants.user(role),
                    Map.of("name", CREATED + "refused-" + role));
            assertThat(refused.getStatusCode()).as(role).isEqualTo(HttpStatus.FORBIDDEN);
        }
        // A workspace owner is no platform administrator either.
        assertThat(send(HttpMethod.POST, "/api/v1/workspaces", workspaceOwner, Map.of("name", CREATED + "refused-owner"))
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(owner.queryForObject("SELECT count(*) FROM workspaces WHERE name LIKE ?", Long.class,
                CREATED + "refused-%")).isZero();
    }

    @Test
    void aBlankSlugIsAMistakeNotARequestToMakeOne() {
        for (String blank : List.of("", "   ")) {
            assertError(send(HttpMethod.PATCH, "/api/v1/workspaces/" + workspace, workspaceOwner, Map.of("slug", blank)),
                    HttpStatus.BAD_REQUEST, "INVALID_SLUG", "workspace '" + blank + "'");
            assertError(send(HttpMethod.PATCH, "/api/v1/projects/" + project.projectId(), workspaceOwner,
                    Map.of("name", "Still named", "slug", blank)), HttpStatus.BAD_REQUEST, "INVALID_SLUG",
                    "project '" + blank + "'");
        }
        assertThat(owner.queryForObject("SELECT name FROM projects WHERE id = ?", String.class, project.projectId()))
                .isNotEqualTo("Still named");
    }

    @Test
    void theSlugComesFromTheNameWhenNoneIsGiven() {
        User newcomer = tenants.platformAdmin();
        String unique = UUID.randomUUID().toString().substring(0, 8);

        ResponseEntity<JsonNode> created = send(HttpMethod.POST, "/api/v1/workspaces", newcomer,
                Map.of("name", CREATED + "Ödeme Servisi " + unique));

        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(created.getBody().at("/data/slug").asText()).isEqualTo(CREATED.toLowerCase() + "odeme-servisi-" + unique);
    }

    @Test
    void badOrReservedOrTakenSlugsAreRefusedWithTheirOwnCodes() {
        User newcomer = tenants.platformAdmin();

        for (String slug : List.of("ab", "Has Space", "UPPER", "-lead", "x".repeat(41))) {
            assertError(send(HttpMethod.POST, "/api/v1/workspaces", newcomer, Map.of("name", "x-" + slug, "slug", slug)),
                    HttpStatus.BAD_REQUEST, "INVALID_SLUG", slug);
        }
        for (String slug : List.of("api", "platform", "login", "register", "account", "invite")) {
            assertError(send(HttpMethod.POST, "/api/v1/workspaces", newcomer, Map.of("name", "Reserved", "slug", slug)),
                    HttpStatus.BAD_REQUEST, "RESERVED_SLUG", slug);
        }
        assertError(send(HttpMethod.POST, "/api/v1/workspaces", newcomer, Map.of("name", " ")),
                HttpStatus.UNPROCESSABLE_CONTENT, "VALIDATION_FAILED", "blank name");
        assertError(send(HttpMethod.POST, "/api/v1/workspaces", newcomer, Map.of("name", "n".repeat(101))),
                HttpStatus.UNPROCESSABLE_CONTENT, "VALIDATION_FAILED", "long name");
        assertThat(send(HttpMethod.GET, "/api/v1/workspaces", newcomer, null).getBody().at("/data")).isEmpty();
    }

    @Test
    void aTakenWorkspaceSlugSuggestsTheNextFreeOne() {
        User newcomer = tenants.platformAdmin();
        String slug = CREATED + UUID.randomUUID().toString().substring(0, 8);
        assertThat(send(HttpMethod.POST, "/api/v1/workspaces", newcomer, Map.of("name", slug, "slug", slug))
                .getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(send(HttpMethod.POST, "/api/v1/workspaces", newcomer, Map.of("name", slug, "slug", slug + "-2"))
                .getStatusCode()).isEqualTo(HttpStatus.CREATED);

        ResponseEntity<JsonNode> taken = send(HttpMethod.POST, "/api/v1/workspaces", newcomer,
                Map.of("name", slug, "slug", slug));

        assertError(taken, HttpStatus.CONFLICT, "SLUG_TAKEN", "taken");
        assertThat(taken.getBody().at("/error/suggestion").asText()).isEqualTo(slug + "-3");
        assertThat(send(HttpMethod.POST, "/api/v1/workspaces", newcomer,
                Map.of("name", slug, "slug", slug + "-3")).getStatusCode()).isEqualTo(HttpStatus.CREATED);
    }

    @Test
    void ownersAndAdminsChangeTheWorkspaceAndMembersAndStrangersCannot() {
        String path = "/api/v1/workspaces/" + workspace;

        for (User manager : List.of(workspaceOwner, workspaceAdmin)) {
            String name = "renamed-" + UUID.randomUUID();
            ResponseEntity<JsonNode> renamed = send(HttpMethod.PATCH, path, manager, Map.of("name", name));
            assertThat(renamed.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(renamed.getBody().at("/data/name").asText()).isEqualTo(name);
        }
        String newSlug = CREATED + UUID.randomUUID().toString().substring(0, 8);
        assertThat(send(HttpMethod.PATCH, path, workspaceOwner, Map.of("slug", newSlug)).getBody().at("/data/slug")
                .asText()).isEqualTo(newSlug);
        assertThat(owner.queryForObject("SELECT slug FROM workspaces WHERE id = ?", String.class, workspace))
                .isEqualTo(newSlug);

        assertError(send(HttpMethod.PATCH, path, editor, Map.of("name", "nope")),
                HttpStatus.FORBIDDEN, "ACCESS_DENIED", "member");
        assertError(send(HttpMethod.PATCH, path, outsider, Map.of("name", "nope")),
                HttpStatus.NOT_FOUND, "WORKSPACE_NOT_FOUND", "stranger");
        assertError(send(HttpMethod.PATCH, "/api/v1/workspaces/999999999", workspaceOwner, Map.of("name", "nope")),
                HttpStatus.NOT_FOUND, "WORKSPACE_NOT_FOUND", "unknown");
        assertError(send(HttpMethod.PATCH, path, workspaceOwner, Map.of()),
                HttpStatus.BAD_REQUEST, "EMPTY_UPDATE", "nothing to change");
        assertError(send(HttpMethod.PATCH, path, workspaceOwner, Map.of("name", "  ")),
                HttpStatus.UNPROCESSABLE_CONTENT, "VALIDATION_FAILED", "blank name");
        assertError(send(HttpMethod.PATCH, path, workspaceOwner, Map.of("slug", "api")),
                HttpStatus.BAD_REQUEST, "RESERVED_SLUG", "reserved");
        String otherSlug = owner.queryForObject("SELECT slug FROM workspaces WHERE id = (SELECT workspace_id "
                + "FROM workspace_members WHERE user_id = ?)", String.class, outsider.id());
        ResponseEntity<JsonNode> taken = send(HttpMethod.PATCH, path, workspaceOwner, Map.of("slug", otherSlug));
        assertError(taken, HttpStatus.CONFLICT, "SLUG_TAKEN", "taken by another workspace");
        assertThat(taken.getBody().at("/error/suggestion").asText()).isEqualTo(otherSlug + "-2");
    }

    /* ── Personal workspace to company ──────────────────────── */

    @Test
    void theOwnerTurnsAPersonalWorkspaceIntoACompanyOnceAndForAll() {
        long personal = personalWorkspace();
        User personalOwner = tenants.workspaceMember(personal, "OWNER");
        String path = "/api/v1/workspaces/" + personal + "/convert-to-company";

        ResponseEntity<JsonNode> converted = send(HttpMethod.POST, path, personalOwner, null);

        assertThat(converted.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(converted.getBody().at("/data/id").asLong()).isEqualTo(personal);
        assertThat(converted.getBody().at("/data/type").asText()).isEqualTo("COMPANY");
        assertThat(converted.getBody().at("/data/role").asText()).isEqualTo("OWNER");
        assertThat(owner.queryForObject("SELECT type FROM workspaces WHERE id = ?", String.class, personal))
                .isEqualTo("COMPANY");

        assertError(send(HttpMethod.POST, path, personalOwner, null), HttpStatus.CONFLICT, "ALREADY_COMPANY", "again");
        assertError(send(HttpMethod.POST, "/api/v1/workspaces/" + workspace + "/convert-to-company", workspaceOwner, null),
                HttpStatus.CONFLICT, "ALREADY_COMPANY", "a company from the start");
        cleanPersonal(personal);
    }

    @Test
    void onlyTheOwnerConvertsAndStrangersLearnNothing() {
        long personal = personalWorkspace();
        User personalOwner = tenants.workspaceMember(personal, "OWNER");
        User personalAdmin = tenants.workspaceMember(personal, "ADMIN");
        User personalMember = tenants.workspaceMember(personal, "MEMBER");
        String path = "/api/v1/workspaces/" + personal + "/convert-to-company";

        assertError(send(HttpMethod.POST, path, personalAdmin, null), HttpStatus.FORBIDDEN, "ACCESS_DENIED", "admin");
        assertError(send(HttpMethod.POST, path, personalMember, null), HttpStatus.FORBIDDEN, "ACCESS_DENIED", "member");
        assertError(send(HttpMethod.POST, path, outsider, null), HttpStatus.NOT_FOUND, "WORKSPACE_NOT_FOUND", "stranger");
        assertError(send(HttpMethod.POST, "/api/v1/workspaces/999999999/convert-to-company", personalOwner, null),
                HttpStatus.NOT_FOUND, "WORKSPACE_NOT_FOUND", "unknown");
        // The global role decides nothing: a platform administrator who is no member is a stranger.
        assertError(send(HttpMethod.POST, path, tenants.platformAdmin(), null), HttpStatus.NOT_FOUND,
                "WORKSPACE_NOT_FOUND", "platform administrator");
        assertThat(owner.queryForObject("SELECT type FROM workspaces WHERE id = ?", String.class, personal))
                .isEqualTo("PERSONAL");
        cleanPersonal(personal);
    }

    @Test
    void twoConversionsAtOnceHaveOneWinnerAndOneAlreadyCompany() throws Exception {
        long personal = personalWorkspace();
        User personalOwner = tenants.workspaceMember(personal, "OWNER");
        String path = "/api/v1/workspaces/" + personal + "/convert-to-company";
        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            List<java.util.concurrent.Future<ResponseEntity<JsonNode>>> calls = new java.util.ArrayList<>();
            for (int i = 0; i < 2; i++) {
                calls.add(pool.submit(() -> {
                    start.await();
                    return send(HttpMethod.POST, path, personalOwner, null);
                }));
            }
            start.countDown();
            List<ResponseEntity<JsonNode>> answers = new java.util.ArrayList<>();
            for (var call : calls) answers.add(call.get(30, java.util.concurrent.TimeUnit.SECONDS));

            assertThat(answers.stream().filter(a -> a.getStatusCode() == HttpStatus.OK)).hasSize(1);
            ResponseEntity<JsonNode> loser = answers.stream().filter(a -> a.getStatusCode() != HttpStatus.OK)
                    .findFirst().orElseThrow();
            assertError(loser, HttpStatus.CONFLICT, "ALREADY_COMPANY", "the second conversion");
            assertThat(owner.queryForObject("SELECT type FROM workspaces WHERE id = ?", String.class, personal))
                    .isEqualTo("COMPANY");
        } finally {
            pool.shutdownNow();
            cleanPersonal(personal);
        }
    }

    @Test
    void theWorkspaceListSaysWhetherTheCallersAccountIsManagedByThatWorkspace() {
        User staff = tenants.workspaceMember(workspace, "MEMBER");
        owner.update("UPDATE users SET managed_by_workspace_id = ? WHERE id = ?", workspace, staff.id());

        ResponseEntity<JsonNode> asStaff = send(HttpMethod.GET, "/api/v1/workspaces", staff, null);
        ResponseEntity<JsonNode> asOwner = send(HttpMethod.GET, "/api/v1/workspaces", workspaceOwner, null);

        assertThat(managedIn(asStaff, workspace)).as("staff account of this workspace").isTrue();
        assertThat(managedIn(asOwner, workspace)).as("an owner is never managed").isFalse();
        // An invited member keeps their own account; the same goes for the one in another workspace.
        owner.update("UPDATE users SET managed_by_workspace_id = NULL WHERE id = ?", staff.id());
        assertThat(managedIn(send(HttpMethod.GET, "/api/v1/workspaces", staff, null), workspace)).isFalse();
    }

    private static boolean managedIn(ResponseEntity<JsonNode> workspaces, long workspaceId) {
        return workspaces.getBody().at("/data").valueStream()
                .filter(ws -> ws.at("/id").asLong() == workspaceId).findFirst().orElseThrow()
                .at("/managed").asBoolean();
    }

    private long personalWorkspace() {
        String slug = CREATED + UUID.randomUUID().toString().substring(0, 8);
        return owner.queryForObject("INSERT INTO workspaces (slug, name, type) VALUES (?, ?, 'PERSONAL') RETURNING id",
                Long.class, slug, slug);
    }

    private void cleanPersonal(long personal) {
        owner.update("DELETE FROM workspace_members WHERE workspace_id = ?", personal);
        owner.update("DELETE FROM workspaces WHERE id = ?", personal);
    }

    /* ── Projects ───────────────────────────────────────────── */

    @Test
    void ownersAndAdminsCreateAndRenameProjectsAndOthersCannot() {
        String path = "/api/v1/workspaces/" + workspace + "/projects";

        ResponseEntity<JsonNode> created = send(HttpMethod.POST, path, workspaceAdmin, Map.of("name", "Payments API"));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(created.getBody().at("/data/slug").asText()).isEqualTo("payments-api");
        assertThat(created.getBody().at("/data/role").asText()).isEqualTo("ADMIN");
        long id = created.getBody().at("/data/id").asLong();

        ResponseEntity<JsonNode> renamed = send(HttpMethod.PATCH, "/api/v1/projects/" + id, workspaceOwner,
                Map.of("name", "Payments", "slug", "payments"));
        assertThat(renamed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(renamed.getBody().at("/data/slug").asText()).isEqualTo("payments");
        assertThat(owner.queryForObject("SELECT name FROM projects WHERE id = ?", String.class, id)).isEqualTo("Payments");

        assertError(send(HttpMethod.POST, path, editor, Map.of("name", "Nope")),
                HttpStatus.FORBIDDEN, "ACCESS_DENIED", "member creates");
        assertError(send(HttpMethod.POST, path, outsider, Map.of("name", "Nope")),
                HttpStatus.NOT_FOUND, "WORKSPACE_NOT_FOUND", "stranger creates");
        assertError(send(HttpMethod.PATCH, "/api/v1/projects/" + project.projectId(), editor, Map.of("name", "Nope")),
                HttpStatus.FORBIDDEN, "ACCESS_DENIED", "member of the project renames");
        assertError(send(HttpMethod.PATCH, "/api/v1/projects/" + project.projectId(), outsider, Map.of("name", "Nope")),
                HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND", "stranger renames");
        User memberOfAnother = tenants.workspaceMember(workspace, "MEMBER");
        assertError(send(HttpMethod.PATCH, "/api/v1/projects/" + project.projectId(), memberOfAnother, Map.of("name", "Nope")),
                HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND", "member without access to the project");
        assertError(send(HttpMethod.PATCH, "/api/v1/projects/" + id, workspaceOwner, Map.of()),
                HttpStatus.BAD_REQUEST, "EMPTY_UPDATE", "nothing to change");
    }

    @Test
    void projectSlugsAreUniqueWithinTheWorkspaceOnly() {
        String path = "/api/v1/workspaces/" + workspace + "/projects";
        assertThat(send(HttpMethod.POST, path, workspaceOwner, Map.of("name", "Billing", "slug", "billing"))
                .getStatusCode()).isEqualTo(HttpStatus.CREATED);

        ResponseEntity<JsonNode> taken = send(HttpMethod.POST, path, workspaceOwner, Map.of("name", "Billing", "slug", "billing"));
        assertError(taken, HttpStatus.CONFLICT, "SLUG_TAKEN", "same workspace");
        assertThat(taken.getBody().at("/error/suggestion").asText()).isEqualTo("billing-2");
        assertError(send(HttpMethod.POST, path, workspaceOwner, Map.of("name", "Api", "slug", "api")),
                HttpStatus.BAD_REQUEST, "RESERVED_SLUG", "reserved");
        assertError(send(HttpMethod.POST, path, workspaceOwner, Map.of("name", "Short", "slug", "ab")),
                HttpStatus.BAD_REQUEST, "INVALID_SLUG", "malformed");

        String otherWorkspace = "/api/v1/workspaces/" + owner.queryForObject(
                "SELECT workspace_id FROM workspace_members WHERE user_id = ?", Long.class, outsider.id()) + "/projects";
        assertThat(send(HttpMethod.POST, otherWorkspace, outsider, Map.of("name", "Billing", "slug", "billing"))
                .getStatusCode()).isEqualTo(HttpStatus.CREATED);
        // Renaming onto a taken slug is refused as well, onto its own slug it is a no-op.
        long second = send(HttpMethod.POST, path, workspaceOwner, Map.of("name", "Second", "slug", "second"))
                .getBody().at("/data/id").asLong();
        assertError(send(HttpMethod.PATCH, "/api/v1/projects/" + second, workspaceOwner, Map.of("slug", "billing")),
                HttpStatus.CONFLICT, "SLUG_TAKEN", "rename onto a taken slug");
        assertThat(send(HttpMethod.PATCH, "/api/v1/projects/" + second, workspaceOwner, Map.of("slug", "second"))
                .getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    /* ── Deleting a project ─────────────────────────────────── */

    @Test
    void theLastProjectOfAWorkspaceCannotBeDeleted() {
        assertError(deleteProject(workspaceOwner, project.projectId(), name(project)),
                HttpStatus.CONFLICT, "LAST_PROJECT", "only project");
        assertThat(owner.queryForObject("SELECT deleted_at IS NULL FROM projects WHERE id = ?", Boolean.class,
                project.projectId())).isTrue();
    }

    @Test
    void theDefaultProjectCannotBeDeletedEvenWhenAnotherProjectExists() {
        ResponseEntity<JsonNode> extra = exchange(HttpMethod.POST,
                "/api/v1/workspaces/" + DefaultWorkspaceMembership.DEFAULT_WORKSPACE_ID + "/projects",
                adminToken(), Map.of("name", CREATED + "extra-" + UUID.randomUUID().toString().substring(0, 8)));
        assertThat(extra.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long extraId = extra.getBody().at("/data/id").asLong();
        try {
            String defaultName = owner.queryForObject("SELECT name FROM projects WHERE id = ?", String.class,
                    DefaultWorkspaceMembership.DEFAULT_PROJECT_ID);
            String path = "/api/v1/projects/" + DefaultWorkspaceMembership.DEFAULT_PROJECT_ID
                    + "?confirm_name=" + java.net.URLEncoder.encode(defaultName, java.nio.charset.StandardCharsets.UTF_8);

            assertError(exchange(HttpMethod.DELETE, path, adminToken(), null),
                    HttpStatus.CONFLICT, "DEFAULT_PROJECT", "default project");
            assertThat(owner.queryForObject("SELECT deleted_at IS NULL FROM projects WHERE id = ?", Boolean.class,
                    DefaultWorkspaceMembership.DEFAULT_PROJECT_ID)).isTrue();
        } finally {
            owner.update("DELETE FROM projects WHERE id = ?", extraId);
        }
    }

    @Test
    void deletingNeedsTheNameAndAManager() {
        TenantScope second = tenants.project(workspace);

        assertError(deleteProject(workspaceOwner, second.projectId(), null),
                HttpStatus.BAD_REQUEST, "CONFIRMATION_MISMATCH", "no name");
        assertError(deleteProject(workspaceOwner, second.projectId(), "something else"),
                HttpStatus.BAD_REQUEST, "CONFIRMATION_MISMATCH", "wrong name");
        assertError(deleteProject(workspaceOwner, second.projectId(), name(second).toUpperCase()),
                HttpStatus.BAD_REQUEST, "CONFIRMATION_MISMATCH", "name in other case");
        assertError(deleteProject(editor, project.projectId(), name(project)),
                HttpStatus.FORBIDDEN, "ACCESS_DENIED", "project editor");
        assertError(deleteProject(outsider, second.projectId(), name(second)),
                HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND", "stranger");
        assertError(deleteProject(workspaceOwner, 999_999_999L, "x"),
                HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND", "unknown");
        assertThat(owner.queryForObject("SELECT count(*) FROM projects WHERE workspace_id = ? AND deleted_at IS NULL",
                Long.class, workspace)).isEqualTo(2L);
    }

    @Test
    void aDeletedProjectIsGoneForEveryoneAndStopsWorking() {
        TenantScope doomed = tenants.project(workspace);
        ProjectData data = tenants.seedProjectData(doomed);
        User member = tenants.projectMember(doomed, "EDITOR");
        tenants.joinProject(member, project, "VIEWER");
        String slug = owner.queryForObject("SELECT slug FROM projects WHERE id = ?", String.class, doomed.projectId());

        ResponseEntity<JsonNode> deleted = deleteProject(workspaceAdmin, doomed.projectId(), name(doomed));

        assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        // Not visible, not reachable, not even by those who were in it.
        for (User user : List.of(workspaceOwner, workspaceAdmin, member)) {
            assertThat(projectIds(send(HttpMethod.GET, "/api/v1/workspaces", user, null)))
                    .as("projects of %s", user.username()).doesNotContain(doomed.projectId());
            assertError(exchangeInProject(doomed.projectId(), HttpMethod.GET, "/api/v1/sources", user.token(), null),
                    HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND", "header of the deleted project");
        }
        assertThat(projectIds(send(HttpMethod.GET, "/api/v1/workspaces", workspaceOwner, null)))
                .containsExactly(project.projectId());
        assertError(send(HttpMethod.PATCH, "/api/v1/projects/" + doomed.projectId(), workspaceOwner, Map.of("name", "back")),
                HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND", "rename after delete");
        assertError(deleteProject(workspaceOwner, doomed.projectId(), name(doomed)),
                HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND", "delete twice");

        // Soft: the rows wait for the purge job, but nothing of the project keeps running.
        assertThat(owner.queryForObject("SELECT deleted_at IS NOT NULL FROM projects WHERE id = ?", Boolean.class,
                doomed.projectId())).isTrue();
        assertThat(owner.queryForObject("SELECT count(*) FROM log_entries WHERE project_id = ?", Long.class,
                doomed.projectId())).isEqualTo(2L);
        assertThat(owner.queryForObject("SELECT enabled FROM log_sources WHERE id = ?", Boolean.class, data.source()))
                .as("source").isFalse();
        assertThat(owner.queryForObject("SELECT revoked_at IS NOT NULL FROM api_keys WHERE id = ?", Boolean.class,
                data.key())).as("api key").isTrue();
        assertThat(owner.queryForObject("SELECT enabled FROM alarm_rules WHERE id = ?", Boolean.class, data.rule()))
                .as("alarm rule").isFalse();
        // The address is free again; the other project was not touched.
        assertThat(send(HttpMethod.POST, "/api/v1/workspaces/" + workspace + "/projects", workspaceOwner,
                Map.of("name", "Again", "slug", slug)).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(owner.queryForObject("SELECT count(*) FROM log_sources WHERE project_id = ? AND enabled",
                Long.class, project.projectId())).isZero();
    }

    @Test
    void deletingOneProjectLeavesTheOthersOfTheWorkspaceAlone() {
        TenantScope doomed = tenants.project(workspace);
        ProjectData keptData = tenants.seedProjectData(project);

        assertThat(deleteProject(workspaceOwner, doomed.projectId(), name(doomed)).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);

        assertThat(owner.queryForObject("SELECT enabled FROM log_sources WHERE id = ?", Boolean.class, keptData.source()))
                .isTrue();
        assertThat(owner.queryForObject("SELECT revoked_at IS NULL FROM api_keys WHERE id = ?", Boolean.class,
                keptData.key())).isTrue();
        assertThat(exchangeInProject(project.projectId(), HttpMethod.GET, "/api/v1/sources", workspaceOwner.token(), null)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    /* ── What a deleted project may still do ────────────────── */

    @Test
    void whatSurvivesTheDeleteInARaceIsDeadAnyway() {
        TenantScope doomed = tenants.project(workspace);
        ProjectData data = tenants.seedProjectData(doomed);
        String token = TenantContext.runAs(doomed.workspaceId(), doomed.projectId(), () -> apiKeys.create(
                new CreateApiKeyRequest("race", List.of("deployments:write"), null, null), new Actor(null, "it"))).token();
        assertThat(apiKeys.verify(token)).as("before the delete").isPresent();

        assertThat(deleteProject(workspaceOwner, doomed.projectId(), name(doomed)).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        // A writer that was already past its check switches things on after the delete.
        owner.update("UPDATE api_keys SET revoked_at = NULL WHERE project_id = ?", doomed.projectId());
        owner.update("UPDATE log_sources SET enabled = true WHERE project_id = ?", doomed.projectId());
        owner.update("UPDATE alarm_rules SET enabled = true WHERE project_id = ?", doomed.projectId());

        assertThat(apiKeys.verify(token)).as("key of a deleted project").isEmpty();
        assertThat(TenantContext.runAsSystem("test", () -> sources.findByEnabledTrue()).stream().map(source -> source.getId()))
                .as("sources the collector would start").doesNotContain(data.source());
        assertThat(TenantContext.runAs(doomed.workspaceId(), doomed.projectId(),
                () -> alarmRules.loadForProject(doomed.projectId()))).as("rules that would be evaluated").isEmpty();
        // The live project keeps working.
        ProjectData alive = tenants.seedProjectData(project);
        owner.update("UPDATE log_sources SET enabled = true WHERE id = ?", alive.source());
        owner.update("UPDATE alarm_rules SET enabled = true WHERE id = ?", alive.rule());
        assertThat(TenantContext.runAsSystem("test", () -> sources.findByEnabledTrue()).stream().map(source -> source.getId()))
                .contains(alive.source());
        assertThat(TenantContext.runAs(project.workspaceId(), project.projectId(),
                () -> alarmRules.loadForProject(project.projectId()))).isNotEmpty();
    }

    @Test
    void writersFailCleanlyAfterTheProjectIsDeleted() {
        TenantScope doomed = tenants.project(workspace);
        ProjectData data = tenants.seedProjectData(doomed);
        assertThat(deleteProject(workspaceOwner, doomed.projectId(), name(doomed)).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);

        Runnable[] writes = {
                () -> apiKeys.create(new CreateApiKeyRequest("late", List.of("deployments:write"), null, null),
                        new Actor(null, "it")),
                () -> sourceService.enable(data.source()),
                () -> sourceService.create(LogSource.builder().name("late").type(LogSourceType.HTTP)
                        .config("{}").build()),
                () -> alarmRuleService.setEnabled(data.rule(), true),
                () -> sourceService.update(data.source(), LogSource.builder().name("late").type(LogSourceType.HTTP)
                        .config("{}").enabled(true).build()),
                () -> sourceService.update(data.source(), updateRequest()),
                () -> alarmRuleService.update(data.rule(), new AlarmRuleRequest("late", AlarmRuleType.NEW_GROUP,
                        Severity.ERROR, null, null, null, null, null, null, true)),
        };
        for (Runnable write : writes) {
            assertThatThrownBy(() -> TenantContext.runAs(doomed.workspaceId(), doomed.projectId(), write))
                    .isInstanceOfSatisfying(ResourceNotFoundException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo("PROJECT_NOT_FOUND"));
        }
        assertThat(owner.queryForObject("SELECT count(*) FROM api_keys WHERE project_id = ? AND name = 'late'",
                Long.class, doomed.projectId())).isZero();
    }

    private static LogSourceUpdateRequest updateRequest() {
        LogSourceUpdateRequest request = new LogSourceUpdateRequest();
        request.setName("late");
        request.setType(LogSourceType.HTTP);
        request.setConfig("{}");
        request.setEnabled(true);
        return request;
    }

    /* ── A demoted administrator with a token that has not expired ─────── */

    @Test
    void aDemotedAdministratorIsRefusedByTheDatabaseNotTrustedByTheToken() {
        // The token says ADMIN; the account in the database is not (any more) one.
        User demoted = tenants.user("ADMIN");
        User target = tenants.user("VIEWER");

        assertThat(send(HttpMethod.POST, "/api/v1/platform/users", demoted,
                Map.of("username", CREATED + "nobody", "role", "VIEWER", "password", "initial-pass-1"))
                .getStatusCode()).as("create user").isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(send(HttpMethod.POST, "/api/v1/platform/users/" + target.id() + "/reset-password", demoted,
                Map.of("password", "another-pass-1")).getStatusCode()).as("reset password")
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(send(HttpMethod.PUT, "/api/v1/platform/settings", demoted,
                Map.of("log_retention_days", 3, "default_engine", "rule", "language", "tr")).getStatusCode())
                .as("settings").isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(send(HttpMethod.POST, "/api/v1/workspaces", demoted, Map.of("name", CREATED + "demoted"))
                .getStatusCode()).as("create workspace").isEqualTo(HttpStatus.FORBIDDEN);

        assertThat(owner.queryForObject("SELECT count(*) FROM users WHERE username = ?", Long.class,
                CREATED + "nobody")).isZero();
        assertThat(owner.queryForObject("SELECT password FROM users WHERE id = ?", String.class, target.id()))
                .isEqualTo("unused");
        assertThat(owner.queryForObject("SELECT count(*) FROM workspaces WHERE name = ?", Long.class,
                CREATED + "demoted")).isZero();
    }

    /* ── Deleting a user who owns workspaces ────────────────── */

    @Test
    void aUserWhoIsTheOnlyOwnerOfAWorkspaceCannotBeDeleted() {
        String workspaceName = owner.queryForObject("SELECT name FROM workspaces WHERE id = ?", String.class, workspace);

        ResponseEntity<JsonNode> refused = exchange(HttpMethod.DELETE, "/api/v1/platform/users/" + workspaceOwner.id(),
                adminToken(), null);

        assertError(refused, HttpStatus.CONFLICT, "SOLE_OWNER", "sole owner");
        assertThat(refused.getBody().at("/error/details").valueStream().map(JsonNode::asText).toList())
                .containsExactly(workspaceName);
        assertThat(owner.queryForObject("SELECT count(*) FROM users WHERE id = ?", Long.class, workspaceOwner.id()))
                .isEqualTo(1L);

        // With a second owner the first can go.
        owner.update("UPDATE workspace_members SET role = 'OWNER' WHERE workspace_id = ? AND user_id = ?", workspace,
                workspaceAdmin.id());
        assertThat(exchange(HttpMethod.DELETE, "/api/v1/platform/users/" + workspaceOwner.id(), adminToken(), null)
                .getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    }

    /* ── Helpers ────────────────────────────────────────────── */

    private ResponseEntity<JsonNode> send(HttpMethod method, String path, User user, Object body) {
        return exchange(method, path, user.token(), body);
    }

    private ResponseEntity<JsonNode> deleteProject(User user, long projectId, String confirmName) {
        String query = confirmName == null ? "" : "?confirm_name=" + java.net.URLEncoder.encode(confirmName,
                java.nio.charset.StandardCharsets.UTF_8);
        return send(HttpMethod.DELETE, "/api/v1/projects/" + projectId + query, user, null);
    }

    private String name(TenantScope scope) {
        return owner.queryForObject("SELECT name FROM projects WHERE id = ?", String.class, scope.projectId());
    }

    private static List<Long> projectIds(ResponseEntity<JsonNode> workspaces) {
        return workspaces.getBody().at("/data").valueStream()
                .flatMap(ws -> ws.at("/projects").valueStream()).map(p -> p.at("/id").asLong()).toList();
    }

    private static void assertError(ResponseEntity<JsonNode> response, HttpStatusCode status, String code, String context) {
        assertThat(response.getStatusCode().value()).as(context).isEqualTo(status.value());
        assertThat(response.getBody().at("/error/code").asText()).as(context).isEqualTo(code);
    }
}
