package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.faultlens.api.security.JwtService;
import com.faultlens.common.dto.LogEventDto;
import com.faultlens.common.enums.Severity;
import com.faultlens.common.tenant.TenantScope;
import com.faultlens.processor.service.LogProcessorService;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

/**
 * P10 / 2.2 acceptance: assigning, commenting on and merging log groups, with their permissions;
 * merged groups route their new entries to the target, and unmerging restores that.
 */
class GroupCollaborationIT extends AbstractIntegrationTest {
    private static final String INITIAL = "initial-pass-1";
    private static final String FINAL = "changed-pass-2";

    @Autowired
    private LogProcessorService processor;

    private final JdbcTemplate jdbc = ownerJdbc();
    @Autowired
    private JwtService jwt;
    private ProjectSource source;
    private TenantFixture tenants;

    @BeforeEach
    void setUp() {
        tenants = new TenantFixture(jdbc, jwt);
    }

    @AfterEach
    void cleanUp() {
        tenants.cleanUp();
    }

    private record User(String username, String token) {
    }

    @Test
    void assignAndFilterByAssignee() {
        String admin = adminToken();
        User editor = user("EDITOR");
        long groupId = process(marker());

        ResponseEntity<JsonNode> unknown = put(admin, groupId, Map.of("assignee", "nobody-" + marker()));
        assertThat(unknown.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(unknown.getBody().at("/error/code").asText()).isEqualTo("UNKNOWN_USER");

        ResponseEntity<JsonNode> assigned = put(admin, groupId, Map.of("assignee", editor.username()));
        assertThat(assigned.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(assigned.getBody().at("/data/assignee").asText()).isEqualTo(editor.username());
        assertThat(put(admin, groupId, Map.of("assignee", editor.username())).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);

        assertThat(listedIds(admin, "&assignee=" + editor.username())).containsExactly(groupId);
        assertThat(timelineTypes(admin, groupId)).first().isEqualTo("ASSIGNED");
        assertThat(get("/api/v1/logs/groups/assignees", editor.token()).getBody().at("/data").toString())
                .contains("\"username\":\"" + editor.username() + "\"");

        Map<String, Object> unassign = new HashMap<>();
        unassign.put("assignee", null);
        assertThat(put(editor.token(), groupId, unassign).getBody().at("/data/assignee").isNull()).isTrue();
        assertThat(timelineTypes(admin, groupId)).first().isEqualTo("UNASSIGNED");

        User viewer = user("VIEWER");
        assertThat(put(viewer.token(), groupId, Map.of("assignee", viewer.username())).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void commentsAreEditedByTheirAuthorAndDeletedByTheAuthorOrAnAdmin() {
        String admin = adminToken();
        User author = user("EDITOR");
        User other = user("EDITOR");
        long groupId = process(marker());
        String path = "/api/v1/logs/groups/" + groupId + "/comments";

        ResponseEntity<JsonNode> created = exchange(HttpMethod.POST, path, author.token(),
                Map.of("body", "  <b>not html</b> — pool size?  "));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long commentId = created.getBody().at("/data/id").asLong();
        assertThat(created.getBody().at("/data").propertyNames())
                .containsExactlyInAnyOrderElementsOf(ApiContractIT.LOG_GROUP_COMMENT);
        assertThat(created.getBody().at("/data/body").asText()).isEqualTo("<b>not html</b> — pool size?");
        assertThat(created.getBody().at("/data/author").asText()).isEqualTo(author.username());

        assertThat(exchange(HttpMethod.POST, path, author.token(), Map.of("body", " ")).getStatusCode())
                .isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT);
        assertThat(exchange(HttpMethod.PUT, path + "/" + commentId, other.token(), Map.of("body", "hijack"))
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        ResponseEntity<JsonNode> edited = exchange(HttpMethod.PUT, path + "/" + commentId, author.token(),
                Map.of("body", "pool size was 10"));
        assertThat(edited.getBody().at("/data/body").asText()).isEqualTo("pool size was 10");
        assertThat(edited.getBody().at("/data/edited_at").isNull()).isFalse();

        assertThat(exchange(HttpMethod.DELETE, path + "/" + commentId, other.token(), null).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(exchange(HttpMethod.DELETE, path + "/" + commentId, admin, null).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(get(path, author.token()).getBody().at("/data")).isEmpty();
        assertThat(timelineTypes(admin, groupId)).contains("COMMENTED");
    }

    @Test
    void mergedGroupsRouteNewEntriesToTheTargetUntilUnmerged() {
        String admin = adminToken();
        User editor = user("EDITOR");
        String sourceMarker = marker();
        String targetMarker = marker();
        long source = process(sourceMarker);
        long target = process(targetMarker);

        ResponseEntity<JsonNode> merged = merge(editor.token(), source, target);
        assertThat(merged.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(merged.getBody().at("/data/merged_into_id").asLong()).isEqualTo(target);
        assertThat(merge(editor.token(), source, target).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        long entryGroup = processEntryGroup(sourceMarker);
        assertThat(entryGroup).isEqualTo(target);
        assertThat(count(target)).isEqualTo(2);
        assertThat(count(source)).isEqualTo(1);
        assertThat(listedIds(admin, "&status=UNRESOLVED,RESOLVED,IGNORED")).contains(target).doesNotContain(source);
        assertThat(timelineTypes(admin, source)).first().isEqualTo("MERGED");
        JsonNode mergedFrom = get("/api/v1/logs/groups/" + target + "/events", admin).getBody().at("/data/0");
        assertThat(mergedFrom.at("/type").asText()).isEqualTo("MERGED_FROM");
        assertThat(mergedFrom.at("/related_group_id").asLong()).isEqualTo(source);

        assertThat(exchange(HttpMethod.POST, "/api/v1/logs/groups/" + source + "/unmerge", editor.token(), null)
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        ResponseEntity<JsonNode> unmerged = exchange(HttpMethod.POST, "/api/v1/logs/groups/" + source + "/unmerge",
                admin, null);
        assertThat(unmerged.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(unmerged.getBody().at("/data/merged_into_id").isNull()).isTrue();
        assertThat(processEntryGroup(sourceMarker)).isEqualTo(source);
        assertThat(exchange(HttpMethod.POST, "/api/v1/logs/groups/" + source + "/unmerge", admin, null)
                .getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void mergesNeverChain() {
        String admin = adminToken();
        long a = process(marker());
        long b = process(marker());
        long c = process(marker());

        assertThat(merge(admin, a, a).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(merge(admin, c, a).getStatusCode()).isEqualTo(HttpStatus.OK);
        // c is merged into a; merging a into b re-points c to b.
        assertThat(merge(admin, a, b).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(jdbc.queryForObject("select merged_into_id from log_groups where id = ?", Long.class, c)).isEqualTo(b);
        // Nothing can be merged into a merged group.
        long d = process(marker());
        ResponseEntity<JsonNode> intoMerged = merge(admin, d, a);
        assertThat(intoMerged.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(intoMerged.getBody().at("/error/code").asText()).isEqualTo("INVALID_MERGE");
        assertThat(merge(admin, d, 999_999_999L).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    /* ── P11 / 7: projects and account ids ──────────────────── */

    @Test
    void assigneeFromAnotherWorkspaceIsRejected() {
        String admin = adminToken();
        long groupId = process(marker());
        TenantFixture.User stranger = tenants.workspaceMember(tenants.workspace(), "OWNER");
        TenantFixture.User colleague = tenants.workspaceMember(source.scope().workspaceId(), "MEMBER");

        for (String name : List.of(stranger.username(), colleague.username())) {
            ResponseEntity<JsonNode> refused = put(admin, groupId, Map.of("assignee", name));
            assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(refused.getBody().at("/error/code").asText()).isEqualTo("UNKNOWN_USER");
            assertThat(get("/api/v1/logs/groups/assignees", admin).getBody().at("/data").toString()).doesNotContain(name);
        }
        assertThat(jdbc.queryForObject("select assignee is null and assignee_user_id is null from log_groups where id = ?",
                Boolean.class, groupId)).isTrue();

        tenants.joinProject(colleague, source.scope(), "VIEWER");
        assertThat(put(admin, groupId, Map.of("assignee", colleague.username())).getStatusCode()).isEqualTo(HttpStatus.OK);
        tenants.removeFromProject(colleague, source.scope());
        assertThat(group(admin, groupId).at("/assignee").asText()).as("stays as history").isEqualTo(colleague.username());
    }

    @Test
    void newOwnerOfAUsernameCannotEditOldComments() {
        User author = user("EDITOR");
        long groupId = process(marker());
        long commentId = comment(author, groupId, "mine");
        assertThat(put(adminToken(), groupId, Map.of("assignee", author.username())).getStatusCode()).isEqualTo(HttpStatus.OK);

        rename(author, author.username() + "-new");
        User impostor = user("EDITOR", author.username());

        assertThat(editComment(impostor, groupId, commentId, "hijack").getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(deleteComment(impostor, groupId, commentId).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(commentOf(groupId).at("/body").asText()).isEqualTo("mine");
        assertThat(commentOf(groupId).at("/author").asText()).isEqualTo(author.username() + "-new");
        assertThat(listedIds(adminToken(), "&assignee=" + impostor.username()))
                .as("the group is not theirs either").isEmpty();
    }

    @Test
    void renamedAuthorCanStillEdit() {
        User author = user("EDITOR");
        long groupId = process(marker());
        long commentId = comment(author, groupId, "first");
        put(adminToken(), groupId, Map.of("assignee", author.username()));
        exchange(HttpMethod.PATCH, "/api/v1/logs/groups/" + groupId, author.token(), Map.of("status", "RESOLVED"));

        User renamed = rename(author, author.username() + "-new");

        ResponseEntity<JsonNode> edited = editComment(renamed, groupId, commentId, "second");
        assertThat(edited.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(edited.getBody().at("/data/author").asText()).isEqualTo(renamed.username());
        assertThat(listedIds(adminToken(), "&assignee=" + renamed.username())).containsExactly(groupId);
        assertThat(listedIds(adminToken(), "&assignee=" + author.username())).isEmpty();
        JsonNode group = group(adminToken(), groupId);
        assertThat(group.at("/assignee").asText()).isEqualTo(renamed.username());
        assertThat(group.at("/resolved_by").asText()).isEqualTo(renamed.username());
        assertThat(get("/api/v1/logs/groups/" + groupId + "/events", adminToken()).getBody().at("/data/0/actor").asText())
                .isEqualTo(renamed.username());
        assertThat(deleteComment(renamed, groupId, commentId).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    }

    @Test
    void aCommentWithoutAnAccountBelongsToNobody() {
        User author = user("EDITOR");
        long groupId = process(marker());
        long commentId = comment(author, groupId, "old");
        jdbc.update("update log_group_comments set author_user_id = null where id = ?", commentId);

        assertThat(editComment(author, groupId, commentId, "x").getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(deleteComment(author, groupId, commentId).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        User admin = new User("admin", adminToken());
        assertThat(editComment(admin, groupId, commentId, "x").getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(commentOf(groupId).at("/author").asText()).as("the stored name").isEqualTo(author.username());
        assertThat(deleteComment(admin, groupId, commentId).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    }

    /** A version from before V31 cleared the name and knew nothing of the id. */
    @Test
    void anIdWithoutANameAssignsNobody() {
        String admin = adminToken();
        User editor = user("EDITOR");
        long groupId = process(marker());
        put(admin, groupId, Map.of("assignee", editor.username()));
        exchange(HttpMethod.PATCH, "/api/v1/logs/groups/" + groupId, editor.token(), Map.of("status", "RESOLVED"));
        jdbc.update("update log_groups set assignee = null, resolved_by = null, status = 'UNRESOLVED' where id = ? "
                + "and assignee_user_id is not null and resolved_by_user_id is not null", groupId);

        JsonNode group = group(admin, groupId);
        assertThat(group.at("/status").asText()).as("the row had both ids").isEqualTo("UNRESOLVED");
        assertThat(group.at("/assignee").isNull()).isTrue();
        assertThat(group.at("/resolved_by").isNull()).isTrue();
        assertThat(listedIds(admin, "&assignee=" + editor.username())).isEmpty();
        Map<String, Object> unassign = new HashMap<>();
        unassign.put("assignee", null);
        assertThat(put(admin, groupId, unassign).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        assertThat(put(admin, groupId, Map.of("assignee", editor.username())).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(listedIds(admin, "&assignee=" + editor.username())).containsExactly(groupId);
        assertThat(timelineTypes(admin, groupId)).first().isEqualTo("ASSIGNED");
    }

    @Test
    void mergeAcrossProjectsIsRefused() {
        String admin = adminToken();
        long own = process(marker());
        TenantScope other = tenants.project(source.scope().workspaceId()); // the admin has access to both
        long foreign = groupIn(other);
        long foreignMerged = groupIn(other);
        jdbc.update("update log_groups set merged_into_id = ? where id = ?", foreign, foreignMerged);
        String before = rowsOf(own, foreign, foreignMerged);

        for (ResponseEntity<JsonNode> refused : List.of(merge(admin, own, foreign), merge(admin, foreign, own))) {
            assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
            assertThat(refused.getBody().at("/error/code").asText()).isEqualTo("GROUP_NOT_FOUND");
        }
        assertThat(exchange(HttpMethod.POST, "/api/v1/logs/groups/" + foreignMerged + "/unmerge", admin, null)
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        assertThat(rowsOf(own, foreign, foreignMerged)).isEqualTo(before);
        assertThat(jdbc.queryForObject("select count(*) from log_group_events where group_id = ?", Long.class, foreign)).isZero();
    }

    @Test
    void timelineAndCommentsCarryTheProjectOfTheGroup() {
        TenantScope project = tenants.project(tenants.workspace());
        TenantFixture.User owner = tenants.workspaceMember(project.workspaceId(), "OWNER");
        long groupId = groupIn(project);
        long target = groupIn(project);
        String path = "/api/v1/logs/groups/" + groupId;

        assertThat(inProject(project, HttpMethod.POST, path + "/comments", owner, Map.of("body", "hello")).getStatusCode())
                .isEqualTo(HttpStatus.CREATED);
        assertThat(inProject(project, HttpMethod.PUT, path + "/assignee", owner, Map.of("assignee", owner.username()))
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(inProject(project, HttpMethod.PATCH, path, owner, Map.of("status", "RESOLVED")).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(inProject(project, HttpMethod.POST, path + "/merge", owner, Map.of("target_id", target)).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(inProject(project, HttpMethod.POST, path + "/unmerge", owner, null).getStatusCode()).isEqualTo(HttpStatus.OK);

        String tenant = project.workspaceId() + "/" + project.projectId() + "/" + owner.id();
        assertThat(jdbc.queryForList("select workspace_id || '/' || project_id || '/' || author_user_id "
                + "from log_group_comments where group_id = ?", String.class, groupId)).containsExactly(tenant);
        assertThat(jdbc.queryForList("select workspace_id || '/' || project_id || '/' || actor_user_id "
                + "from log_group_events where group_id in (?, ?)", String.class, groupId, target))
                .hasSize(7).containsOnly(tenant);
    }

    /* ── Helpers ────────────────────────────────────────────── */

    private long groupIn(TenantScope project) {
        return jdbc.queryForObject("insert into log_groups (workspace_id, project_id, fingerprint, first_message, severity) "
                        + "values (?, ?, ?, 'foreign', 'ERROR') returning id", Long.class,
                project.workspaceId(), project.projectId(), "collab-" + UUID.randomUUID());
    }

    private String rowsOf(long... groupIds) {
        StringBuilder rows = new StringBuilder();
        for (long id : groupIds) {
            rows.append(jdbc.queryForObject("select to_jsonb(g)::text from log_groups g where id = ?", String.class, id));
        }
        return rows.toString();
    }

    private ResponseEntity<JsonNode> inProject(TenantScope project, HttpMethod method, String path,
                                               TenantFixture.User user, Object body) {
        return exchangeInProject(project.projectId(), method, path, user.token(), body);
    }

    private long comment(User author, long groupId, String body) {
        ResponseEntity<JsonNode> created = exchange(HttpMethod.POST, "/api/v1/logs/groups/" + groupId + "/comments",
                author.token(), Map.of("body", body));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return created.getBody().at("/data/id").asLong();
    }

    private ResponseEntity<JsonNode> editComment(User user, long groupId, long commentId, String body) {
        return exchange(HttpMethod.PUT, "/api/v1/logs/groups/" + groupId + "/comments/" + commentId, user.token(),
                Map.of("body", body));
    }

    private ResponseEntity<JsonNode> deleteComment(User user, long groupId, long commentId) {
        return exchange(HttpMethod.DELETE, "/api/v1/logs/groups/" + groupId + "/comments/" + commentId, user.token(), null);
    }

    /** The group's only comment, as everybody sees it. */
    private JsonNode commentOf(long groupId) {
        JsonNode comments = get("/api/v1/logs/groups/" + groupId + "/comments", adminToken()).getBody().at("/data");
        assertThat(comments).hasSize(1);
        return comments.get(0);
    }

    private JsonNode group(String token, long groupId) {
        return get("/api/v1/logs/groups/" + groupId, token).getBody().at("/data");
    }

    private User rename(User user, String username) {
        ResponseEntity<JsonNode> renamed = exchange(HttpMethod.PUT, "/api/v1/auth/profile", user.token(),
                Map.of("username", username, "email", username + "@example.com", "current_password", FINAL));
        assertThat(renamed.getStatusCode()).as("%s", renamed.getBody()).isEqualTo(HttpStatus.OK);
        return new User(username, renamed.getBody().at("/data/token").asText());
    }

    /** Creates a user through the admin API and completes its first-login password change. */
    private User user(String role) {
        return user(role, "collab-" + role.toLowerCase(Locale.ROOT) + "-" + UUID.randomUUID().toString().substring(0, 8));
    }

    private User user(String role, String username) {
        ResponseEntity<JsonNode> created = exchange(HttpMethod.POST, "/api/v1/platform/users", adminToken(),
                Map.of("username", username, "role", role, "password", INITIAL));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String restricted = login(username, INITIAL).getBody().at("/data/token").asText();
        ResponseEntity<JsonNode> changed = exchange(HttpMethod.PUT, "/api/v1/auth/password", restricted,
                Map.of("current_password", INITIAL, "new_password", FINAL));
        assertThat(changed.getStatusCode()).isEqualTo(HttpStatus.OK);
        return new User(username, changed.getBody().at("/data/token").asText());
    }

    /** Letters only: digits are normalized away by the fingerprint, letters keep groups apart. */
    private static String marker() {
        StringBuilder marker = new StringBuilder("GroupCollaborationIT");
        for (int i = 0; i < 24; i++) {
            marker.append((char) ('a' + ThreadLocalRandom.current().nextInt(26)));
        }
        return marker.toString();
    }

    /** Processes one ERROR entry with the marker and returns the group it was stored in. */
    private long processEntryGroup(String marker) {
        if (source == null) {
            source = createProjectSource();
        }
        String message = "java.lang.IllegalStateException: " + marker;
        String id = UUID.randomUUID().toString();
        inSourceScope(source, () -> processor.processBatchAttempt(List.of(fromSource(source, LogEventDto.builder()
                .id(id)
                .source("it")
                .serviceName("collab-" + id)
                .severity(Severity.ERROR)
                .message(message)
                .rawLine(message)
                .timestamp(Instant.now())
                .build()))));
        return jdbc.queryForObject("select group_id from log_entries where service_name = ?", Long.class,
                "collab-" + id);
    }

    /** Processes one entry of a new group and returns that group's id. */
    private long process(String marker) {
        processEntryGroup(marker);
        return jdbc.queryForObject("select id from log_groups where first_message like ?", Long.class,
                "%" + marker + "%");
    }

    private long count(long groupId) {
        return jdbc.queryForObject("select count from log_groups where id = ?", Long.class, groupId);
    }

    private ResponseEntity<JsonNode> put(String token, long groupId, Map<String, Object> body) {
        return exchange(HttpMethod.PUT, "/api/v1/logs/groups/" + groupId + "/assignee", token, body);
    }

    private ResponseEntity<JsonNode> merge(String token, long source, long target) {
        return exchange(HttpMethod.POST, "/api/v1/logs/groups/" + source + "/merge", token,
                Map.of("target_id", target));
    }

    private List<String> timelineTypes(String token, long id) {
        List<String> types = new ArrayList<>();
        get("/api/v1/logs/groups/" + id + "/events", token).getBody().at("/data")
                .forEach(event -> types.add(event.at("/type").asText()));
        return types;
    }

    private List<Long> listedIds(String token, String query) {
        List<Long> ids = new ArrayList<>();
        get("/api/v1/logs/groups?size=1000" + query, token).getBody().at("/data/content")
                .forEach(group -> ids.add(group.at("/id").asLong()));
        return ids;
    }
}
