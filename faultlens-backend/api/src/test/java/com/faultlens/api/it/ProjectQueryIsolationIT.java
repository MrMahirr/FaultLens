package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.faultlens.api.it.TenantFixture.ProjectData;
import com.faultlens.api.it.TenantFixture.User;
import com.faultlens.api.model.Alarm;
import com.faultlens.api.model.AlarmRule;
import com.faultlens.api.model.ApiKey;
import com.faultlens.api.repository.AlarmRepository;
import com.faultlens.api.repository.AlarmRuleRepository;
import com.faultlens.api.repository.ApiKeyRepository;
import com.faultlens.api.security.JwtService;
import com.faultlens.collector.model.LogSource;
import com.faultlens.collector.repository.LogSourceRepository;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.common.tenant.TenantScope;
import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * P11 / 7 acceptance: whoever works in a project sees and changes the rows of that project only. Two
 * workspaces with the same data; the caller is an admin, but only in the first one. An id of the
 * other project answers exactly like one that does not exist, and leaves the other row as it was.
 */
class ProjectQueryIsolationIT extends AbstractIntegrationTest {
    private static final long UNKNOWN = 999_999_999_999L;

    private final JdbcTemplate jdbc = ownerJdbc();
    /** The application's own connections, here only to take part in a transaction of an EntityManager. */
    @Autowired
    private JdbcTemplate appJdbc;
    @Autowired
    private JwtService jwt;
    @Autowired
    private EntityManager entityManager;
    @Autowired
    private TransactionTemplate transaction;
    @Autowired
    private AlarmRepository alarmRepository;
    @Autowired
    private AlarmRuleRepository ruleRepository;
    @Autowired
    private ApiKeyRepository keyRepository;
    @Autowired
    private LogSourceRepository sourceRepository;

    private TenantFixture tenants;
    private User admin;
    private ProjectData own;
    private ProjectData foreign;
    private Map<String, String> foreignBefore;

    @BeforeEach
    void setUp() {
        tenants = new TenantFixture(jdbc, jwt);
        own = tenants.seedProjectData(tenants.project(tenants.workspace()));
        foreign = tenants.seedProjectData(tenants.project(tenants.workspace()));
        admin = tenants.workspaceMember(own.project().workspaceId(), "OWNER");
        foreignBefore = tenants.snapshotProject(foreign.project());
    }

    @AfterEach
    void cleanUp() {
        tenants.cleanUp();
    }

    /** Whatever a test did: the other project is complete and unchanged. */
    @AfterEach
    void theOtherProjectIsUntouched() {
        assertThat(tenants.snapshotProject(foreign.project())).isEqualTo(foreignBefore);
    }

    /* ── Reading ────────────────────────────────────────────── */

    @Test
    void logs() {
        assertThat(ids("/api/v1/logs")).containsExactlyInAnyOrder(own.entry(), own.neighbour());
        assertThat(data("/api/v1/logs").at("/total_elements").asLong()).isEqualTo(2);
        assertThat(ids("/api/v1/logs?search=" + foreign.marker())).isEmpty();
        assertThat(ids("/api/v1/logs?sourceId=" + foreign.source())).isEmpty();
        assertThat(ids("/api/v1/logs?sourceId=" + own.source())).containsExactly(own.entry());

        JsonNode detail = data("/api/v1/logs/" + own.entry());
        assertThat(detail.at("/log/id").asLong()).isEqualTo(own.entry());
        assertThat(idsOf(detail.at("/analyses"))).containsExactly(own.analysis());
        isUnknown(HttpMethod.GET, "/api/v1/logs/%d", foreign.entry(), null);
    }

    /** Analyses hang on the group id alone; a row of another project must not slip in. */
    @Test
    void analysesOfALogEntryStayInItsProject() {
        jdbc.update("insert into analyses (workspace_id, project_id, log_group_id, root_cause, analyzed_at) "
                + "values (?, ?, ?, 'stray', now())", foreign.project().workspaceId(), foreign.project().projectId(), own.group());
        foreignBefore = tenants.snapshotProject(foreign.project());

        assertThat(idsOf(data("/api/v1/logs/" + own.entry()).at("/analyses"))).containsExactly(own.analysis());
    }

    /** Entries without a source and pod have nothing but the project to tell them apart. */
    @Test
    void context() {
        JsonNode context = data("/api/v1/logs/" + own.neighbour() + "/context");
        assertThat(idsOf(context.at("/entries"))).containsExactly(own.neighbour());
        isUnknown(HttpMethod.GET, "/api/v1/logs/%d/context", foreign.entry(), null);
    }

    @Test
    void stats() {
        JsonNode stats = data("/api/v1/logs/stats?windowMinutes=30");
        assertThat(stats.at("/ERROR").asLong()).isEqualTo(2);
        assertThat(stats.at("/total").asLong()).isEqualTo(2);
        JsonNode alarms = data("/api/v1/alarms/stats");
        assertThat(alarms.at("/active").asLong()).isEqualTo(1);
        assertThat(alarms.at("/open_critical").asLong()).isEqualTo(1);
    }

    @Test
    void groups() {
        assertThat(ids("/api/v1/logs/groups")).containsExactly(own.group());
        assertThat(data("/api/v1/logs/groups").at("/total_elements").asLong()).isEqualTo(1);
        assertThat(ids("/api/v1/logs/groups/" + own.group() + "/entries")).containsExactly(own.entry());
        assertThat(ids("/api/v1/logs/groups/" + foreign.group() + "/entries")).isEmpty();
        isUnknown(HttpMethod.GET, "/api/v1/logs/groups/%d", foreign.group(), null);
        isUnknown(HttpMethod.PATCH, "/api/v1/logs/groups/%d", foreign.group(), Map.of("status", "RESOLVED"));
        isUnknown(HttpMethod.PUT, "/api/v1/logs/groups/%d/assignee", foreign.group(), Map.of("assignee", admin.username()));
        isUnknown(HttpMethod.POST, "/api/v1/logs/groups/%d/unmerge", foreign.group(), null);
        isUnknown(HttpMethod.POST, "/api/v1/logs/groups/%d/merge", foreign.group(), Map.of("target_id", own.group()));
        ResponseEntity<JsonNode> merge = call(HttpMethod.POST, "/api/v1/logs/groups/" + own.group() + "/merge",
                Map.of("target_id", foreign.group()));
        assertThat(merge.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(row("log_groups", own.group())).contains("\"merged_into_id\": null");
    }

    @Test
    void comments() {
        String comments = "/api/v1/logs/groups/%d/comments";
        assertThat(idsOf(data(comments.formatted(own.group())))).containsExactly(own.comment());
        isUnknown(HttpMethod.GET, comments, foreign.group(), null);
        isUnknown(HttpMethod.POST, comments, foreign.group(), Map.of("body", "x"));
        isUnknown(HttpMethod.PUT, comments + "/" + foreign.comment(), foreign.group(), Map.of("body", "x"));
        isUnknown(HttpMethod.DELETE, comments + "/" + foreign.comment(), foreign.group(), null);
        // Through a group of one's own.
        isUnknown(HttpMethod.DELETE, "/api/v1/logs/groups/" + own.group() + "/comments/%d", foreign.comment(), null);
    }

    @Test
    void events() {
        assertThat(idsOf(data("/api/v1/logs/groups/" + own.group() + "/events"))).containsExactly(own.event());
        isUnknown(HttpMethod.GET, "/api/v1/logs/groups/%d/events", foreign.group(), null);
    }

    @Test
    void analyses() {
        assertThat(ids("/api/v1/analyses")).containsExactly(own.analysis());
        assertThat(data("/api/v1/analyses").at("/total_elements").asLong()).isEqualTo(1);
        assertThat(ids("/api/v1/analyses?sourceId=" + foreign.source())).isEmpty();
        isUnknown(HttpMethod.GET, "/api/v1/analyses/%d", foreign.analysis(), null);
        isUnknown(HttpMethod.POST, "/api/v1/analyses/trigger/%d", foreign.group(), null);
    }

    @Test
    void alarms() {
        assertThat(ids("/api/v1/alarms")).containsExactly(own.alarm());
        assertThat(ids("/api/v1/alarms?status=ACTIVE&severity=CRITICAL")).containsExactly(own.alarm());
        isUnknown(HttpMethod.PUT, "/api/v1/alarms/%d/ack", foreign.alarm(), null);
        isUnknown(HttpMethod.PUT, "/api/v1/alarms/%d/resolve", foreign.alarm(), null);
        isUnknown(HttpMethod.DELETE, "/api/v1/alarms/%d", foreign.alarm(), null);
        assertThat(call(HttpMethod.DELETE, "/api/v1/alarms/" + own.alarm(), null).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(ids("/api/v1/alarms")).isEmpty();
    }

    @Test
    void rules() {
        Map<String, Object> rule = Map.of("name", "x", "type", "NEW_GROUP", "severity", "ERROR");
        assertThat(idsOf(data("/api/v1/alarms/rules"))).containsExactly(own.rule());
        isUnknown(HttpMethod.GET, "/api/v1/alarms/rules/%d", foreign.rule(), null);
        isUnknown(HttpMethod.PUT, "/api/v1/alarms/rules/%d", foreign.rule(), rule);
        isUnknown(HttpMethod.POST, "/api/v1/alarms/rules/%d/enable", foreign.rule(), null);
        isUnknown(HttpMethod.POST, "/api/v1/alarms/rules/%d/disable", foreign.rule(), null);
        isUnknown(HttpMethod.DELETE, "/api/v1/alarms/rules/%d", foreign.rule(), null);
        assertThat(call(HttpMethod.DELETE, "/api/v1/alarms/rules/" + own.rule(), null).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
    }

    @Test
    void aRuleCannotPointToASourceOfAnotherProject() {
        ResponseEntity<JsonNode> foreignSource = call(HttpMethod.POST, "/api/v1/alarms/rules", ruleFor(foreign.source()));
        ResponseEntity<JsonNode> unknownSource = call(HttpMethod.POST, "/api/v1/alarms/rules", ruleFor(UNKNOWN));
        isSameRefusal(foreignSource, unknownSource);
        assertThat(foreignSource.getBody().at("/error/code").asText()).isEqualTo("SOURCE_NOT_FOUND");

        assertThat(call(HttpMethod.PUT, "/api/v1/alarms/rules/" + own.rule(), ruleFor(foreign.source())).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(idsOf(data("/api/v1/alarms/rules"))).containsExactly(own.rule());
        assertThat(call(HttpMethod.PUT, "/api/v1/alarms/rules/" + own.rule(), ruleFor(own.source())).getStatusCode())
                .isEqualTo(HttpStatus.OK);
    }

    @Test
    void sources() {
        Map<String, Object> source = Map.of("name", "x", "type", "HTTP", "config", "{}", "enabled", false);
        assertThat(idsOf(data("/api/v1/sources"))).containsExactly(own.source());
        isUnknown(HttpMethod.PUT, "/api/v1/sources/%d", foreign.source(), source);
        isUnknown(HttpMethod.POST, "/api/v1/sources/%d/test", foreign.source(), null);
        isUnknown(HttpMethod.POST, "/api/v1/sources/%d/enable", foreign.source(), null);
        isUnknown(HttpMethod.POST, "/api/v1/sources/%d/disable", foreign.source(), null);
        isUnknown(HttpMethod.DELETE, "/api/v1/sources/%d", foreign.source(), null);
        assertThat(call(HttpMethod.DELETE, "/api/v1/sources/" + own.source(), null).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(data("/api/v1/sources")).isEmpty();
    }

    @Test
    void deployments() {
        assertThat(ids("/api/v1/deployments")).containsExactly(own.deployment());
        assertThat(data("/api/v1/deployments").at("/total_elements").asLong()).isEqualTo(1);
        assertThat(ids("/api/v1/deployments?q=" + foreign.marker())).isEmpty();
    }

    @Test
    void keys() {
        assertThat(idsOf(data("/api/v1/api-keys"))).containsExactly(own.key());
        isUnknown(HttpMethod.DELETE, "/api/v1/api-keys/%d", foreign.key(), null);
        isSameRefusal(call(HttpMethod.POST, "/api/v1/api-keys", keyFor(foreign.source())),
                call(HttpMethod.POST, "/api/v1/api-keys", keyFor(UNKNOWN)));
        assertThat(call(HttpMethod.DELETE, "/api/v1/api-keys/" + own.key(), null).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(row("api_keys", own.key())).doesNotContain("\"revoked_at\": null");
    }

    /* ── Deleting many ──────────────────────────────────────── */

    @Test
    void deletingAllAnalysesKeepsThoseOfOtherProjects() {
        assertThat(call(HttpMethod.DELETE, "/api/v1/analyses?sourceId=" + foreign.source(), null).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(ids("/api/v1/analyses")).containsExactly(own.analysis());

        assertThat(call(HttpMethod.DELETE, "/api/v1/analyses", null).getStatusCode()).isEqualTo(HttpStatus.OK);

        assertThat(ids("/api/v1/analyses")).isEmpty();
    }

    @Test
    void clearingLogsKeepsThoseOfOtherProjects() {
        assertThat(call(HttpMethod.DELETE, "/api/v1/logs/clear?sourceId=" + foreign.source(), null).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(ids("/api/v1/logs")).hasSize(2);

        call(HttpMethod.DELETE, "/api/v1/logs/clear?sourceId=" + own.source(), null);

        assertThat(ids("/api/v1/logs")).containsExactly(own.neighbour());
    }

    /* ── Entities ───────────────────────────────────────────── */

    /**
     * Changes that go through an entity carry the project in the UPDATE itself, not only in the
     * check before: a row that is in another project by then is not written. In the system scope, so
     * that the row level security of the database does not answer for the statement.
     */
    @Test
    void updatesOfEntitiesNameTheProject() {
        updateAfterMove(Alarm.class, "alarms", own.alarm(), alarm -> alarm.setMessage("changed"));
        updateAfterMove(AlarmRule.class, "alarm_rules", own.rule(), rule -> rule.setName("changed"));
        updateAfterMove(ApiKey.class, "api_keys", own.key(), key -> key.setName("changed"));
        updateAfterMove(LogSource.class, "log_sources", own.source(), source -> source.setName("changed"));
    }

    private <T> void updateAfterMove(Class<T> entity, String table, long id, Consumer<T> change) {
        assertThatThrownBy(() -> TenantContext.runAsSystem("test", () -> transaction.executeWithoutResult(status -> {
            T row = entityManager.find(entity, id);
            appJdbc.update("update " + table + " set workspace_id = ?, project_id = ? where id = ?",
                    foreign.project().workspaceId(), foreign.project().projectId(), id);
            change.accept(row);
            entityManager.flush();
        }))).as(table).hasRootCauseInstanceOf(org.hibernate.StaleStateException.class);
        assertThat(row(table, id)).as("rolled back").contains("\"project_id\": " + own.project().projectId());
    }

    /**
     * save() finds the row by id alone, so an entity built by hand could reach one of another project.
     * In the system scope, where only the guard is left; in a project the database hides the row.
     */
    @Test
    void anEntityOfThisProjectCannotBeSavedOverARowOfAnother() {
        Long workspace = own.project().workspaceId();
        Long project = own.project().projectId();
        isRefused(() -> alarmRepository.save(Alarm.builder().id(foreign.alarm()).workspaceId(workspace)
                .projectId(project).message("hijack").build()));
        isRefused(() -> ruleRepository.save(AlarmRule.builder().id(foreign.rule()).workspaceId(workspace)
                .projectId(project).name("hijack").build()));
        isRefused(() -> keyRepository.save(ApiKey.builder().id(foreign.key()).workspaceId(workspace)
                .projectId(project).name("hijack").build()));
        isRefused(() -> sourceRepository.save(LogSource.builder().id(foreign.source()).workspaceId(workspace)
                .projectId(project).name("hijack").build()));
        // The right project does not make up for a wrong workspace.
        isRefused(() -> alarmRepository.save(Alarm.builder().id(foreign.alarm()).workspaceId(workspace)
                .projectId(foreign.project().projectId()).message("hijack").build()));
    }

    private static void isRefused(Runnable save) {
        assertThatThrownBy(() -> TenantContext.runAsSystem("test", save)).hasStackTraceContaining("it cannot be moved");
    }

    /* ── Helpers ────────────────────────────────────────────── */

    /** {@code path} with the id of another project answers like with one that does not exist. */
    private void isUnknown(HttpMethod method, String path, long foreignId, Object body) {
        ResponseEntity<JsonNode> other = call(method, path.formatted(foreignId), body);
        ResponseEntity<JsonNode> unknown = call(method, path.formatted(UNKNOWN), body);
        assertThat(other.getStatusCode()).as("%s %s", method, path).isEqualTo(HttpStatus.NOT_FOUND);
        isSameRefusal(other, unknown, foreignId);
    }

    private static void isSameRefusal(ResponseEntity<JsonNode> other, ResponseEntity<JsonNode> unknown, long... foreignId) {
        assertThat(other.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND).isEqualTo(unknown.getStatusCode());
        assertThat(other.getBody().at("/error/code")).isEqualTo(unknown.getBody().at("/error/code"));
        String message = other.getBody().at("/error/message").asText();
        for (long id : foreignId) {
            message = message.replace(Long.toString(id), Long.toString(UNKNOWN));
        }
        assertThat(message).isNotBlank().isEqualTo(unknown.getBody().at("/error/message").asText());
    }

    private static Map<String, Object> ruleFor(long sourceId) {
        return Map.of("name", "x", "type", "NEW_GROUP", "severity", "ERROR", "source_ids", List.of(sourceId));
    }

    private static Map<String, Object> keyFor(long sourceId) {
        return Map.of("name", "x", "scopes", List.of("logs:ingest"), "source_id", sourceId);
    }

    private ResponseEntity<JsonNode> call(HttpMethod method, String path, Object body) {
        return exchangeInProject(own.project().projectId(), method, path, admin.token(), body);
    }

    private JsonNode data(String path) {
        ResponseEntity<JsonNode> response = call(HttpMethod.GET, path, null);
        assertThat(response.getStatusCode()).as(path).isEqualTo(HttpStatus.OK);
        return response.getBody().at("/data");
    }

    /** Ids on the page. */
    private List<Long> ids(String path) {
        return idsOf(data(path).at("/content"));
    }

    private static List<Long> idsOf(JsonNode rows) {
        assertThat(rows.isArray()).isTrue();
        List<Long> ids = new ArrayList<>();
        rows.forEach(row -> ids.add(row.at("/id").asLong()));
        return ids;
    }

    private String row(String table, long id) {
        return jdbc.queryForObject("select jsonb_pretty(to_jsonb(t)) from " + table + " t where id = ?", String.class, id);
    }
}
