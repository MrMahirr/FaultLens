package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.faultlens.api.it.LiveSocketClient.LiveSocket;
import com.faultlens.api.it.TenantFixture.User;
import com.faultlens.api.security.JwtService;
import com.faultlens.api.service.InAppNotificationService;
import com.faultlens.collector.kafka.LogEventProducer;
import com.faultlens.common.dto.LogEventDto;
import com.faultlens.common.enums.Severity;
import com.faultlens.common.tenant.TenantScope;
import com.faultlens.common.text.LocalizedText;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.config.FixedRateTask;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import tools.jackson.databind.JsonNode;

/**
 * P11 / 6 acceptance: a live session sees its own project only and ends with the membership. The
 * periodic access check is off in this profile (application-test.yml), so what closes a session
 * within seconds here is the announcement on Redis.
 */
class RealtimeIsolationIT extends AbstractIntegrationTest {
    private static final int ACCESS_LOST = 4403;

    @Autowired
    private LogEventProducer producer;
    @Autowired
    private InAppNotificationService inApp;
    private final JdbcTemplate jdbc = ownerJdbc();
    @Autowired
    private JwtService jwt;
    @Autowired
    private ScheduledTaskHolder scheduledTasks;
    @Autowired
    private com.faultlens.api.ws.LogWebSocketHandler wsHandler;

    private LiveSocketClient sockets;
    private TenantFixture tenants;
    private TenantScope project;
    private TenantScope other;
    private User owner;

    @BeforeEach
    void setUp() {
        sockets = new LiveSocketClient(port, inApp);
        tenants = new TenantFixture(jdbc, jwt);
        long workspace = tenants.workspace();
        project = tenants.project(workspace);
        other = tenants.project(workspace);
        owner = tenants.workspaceMember(workspace, "OWNER");
    }

    @AfterEach
    void cleanUp() {
        sockets.close();
        tenants.cleanUp();
    }

    @Test
    void socketReceivesOnlyItsProject() throws Exception {
        LiveSocket own = connect(owner, project);
        LiveSocket foreign = connect(owner, other);
        String foreignMarker = marker();
        String ownMarker = marker();

        sendError(createSource(other), foreignMarker);
        // Redis messages may overtake each other: wait until the foreign one was really delivered.
        foreign.awaitMessage(foreignMarker);
        sendError(createSource(project), ownMarker);
        own.awaitMessage(ownMarker);

        assertThat(own.received(foreignMarker)).as("entry of the other project").isFalse();
        assertThat(foreign.received(ownMarker)).as("entry of this project in the other one").isFalse();
    }

    @Test
    void alarmNotificationReachesOnlyItsProject() throws Exception {
        LiveSocket own = connect(owner, project);
        LiveSocket foreign = connect(owner, other);
        String foreignMarker = marker();
        String ownMarker = marker();
        createPatternRule(other, "foreign-rule", foreignMarker);
        createPatternRule(project, "own-rule", ownMarker);

        sendError(createSource(other), foreignMarker);
        foreign.awaitMessage("Alarm: foreign-rule");
        sendError(createSource(project), ownMarker);
        own.awaitMessage("Alarm: own-rule");

        assertThat(own.received("Alarm: foreign-rule")).isFalse();
        assertThat(foreign.received("Alarm: own-rule")).isFalse();
    }

    @Test
    void assignmentNoticeReachesTheAssigneeInTheGroupsProjectOnly() throws Exception {
        User editor = tenants.projectMember(project, "EDITOR");
        tenants.joinProject(editor, other, "EDITOR");
        LiveSocket own = connect(editor, project);
        LiveSocket elsewhere = connect(editor, other);
        LiveSocket colleague = connect(owner, project);
        String marker = marker();
        sendError(createSource(project), marker);
        own.awaitMessage(marker);
        long group = jdbc.queryForObject("SELECT id FROM log_groups WHERE project_id = ? AND first_message LIKE ?",
                Long.class, project.projectId(), "%" + marker + "%");

        assertThat(exchangeInProject(project.projectId(), HttpMethod.PUT, "/api/v1/logs/groups/" + group + "/assignee",
                owner.token(), Map.of("assignee", editor.username())).getStatusCode()).isEqualTo(HttpStatus.OK);
        own.awaitMessage("GROUP_ASSIGNED");
        inApp.sendTest(editor.id(), text("later"), text("later"));
        elsewhere.awaitMessage("later");

        assertThat(elsewhere.received("GROUP_ASSIGNED")).isFalse();
        assertThat(colleague.received("GROUP_ASSIGNED")).isFalse();
    }

    @Test
    void socketWithoutProjectReceivesOnlyItsUsersNotifications() throws Exception {
        // A user's own channel for pages outside any project.
        User settingsUser = tenants.workspaceMember(tenants.workspace(), "OWNER");
        LiveSocket settings = sockets.connectWithoutProject(settingsUser);
        LiveSocket own = connect(owner, project);
        // The project's own owner on a page outside any project: access to the project is not enough.
        LiveSocket ownerOutsideProject = sockets.connectWithoutProject(owner);
        String marker = marker();
        createPatternRule(project, "own-rule", marker);

        sendError(createSource(project), marker);
        own.awaitMessage("Alarm: own-rule");
        inApp.sendTest(owner.id(), text("other-user-test"), text("other-user-test"));
        own.awaitMessage("other-user-test");
        // Control: this socket is connected and receives what is addressed to its user, so that what it
        // does not receive below was held back and not just missed.
        ownerOutsideProject.awaitMessage("other-user-test");
        inApp.sendTest(settingsUser.id(), text("my-test"), text("my-test"));
        settings.awaitMessage("my-test");

        assertThat(ownerOutsideProject.received(marker)).as("log of the project, user has access").isFalse();
        assertThat(ownerOutsideProject.received("Alarm: own-rule")).as("alarm of the project, user has access").isFalse();
        assertThat(settings.received(marker)).as("log or alarm of a project").isFalse();
        assertThat(settings.received("other-user-test")).as("notification of another user").isFalse();
        assertThat(own.received("my-test")).isFalse();
    }

    @Test
    void handshakeWithoutAccessIsRefused() {
        User member = tenants.projectMember(project, "VIEWER");
        TenantScope foreign = tenants.project(tenants.workspace());

        assertThat(handshakeStatus(member, "?project=" + other.projectId())).isEqualTo(403);
        assertThat(handshakeStatus(member, "?project=" + foreign.projectId())).isEqualTo(403);
        assertThat(handshakeStatus(member, "?project=" + Long.MAX_VALUE)).isEqualTo(403);
        assertThat(handshakeStatus(tenants.user("ADMIN"), "?project=" + project.projectId())).isEqualTo(403);
        assertThat(handshakeStatus(member, "?other=1")).isEqualTo(400);
        assertThat(handshakeStatus(member, "?project=")).isEqualTo(400);
        assertThat(handshakeStatus(member, "?project=abc")).isEqualTo(400);
    }

    @Test
    void removedMemberIsDisconnectedWithin10Seconds() throws Exception {
        User removed = createDefaultProjectViewer();
        User staying = createDefaultProjectViewer();
        LiveSocket removedSocket = connect(removed, defaultProject());
        LiveSocket stayingSocket = connect(staying, defaultProject());

        // A changed role keeps the access, and with it the session.
        assertThat(exchange(HttpMethod.PUT, "/api/v1/platform/users/" + staying.id() + "/role", adminToken(),
                Map.of("role", "EDITOR")).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(exchange(HttpMethod.DELETE, "/api/v1/platform/users/" + removed.id(), adminToken(), null).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);

        assertThat(removedSocket.closeCode.get(10, TimeUnit.SECONDS)).isEqualTo(ACCESS_LOST);
        inApp.sendTest(staying.id(), text("still here"), text("still here"));
        stayingSocket.awaitMessage("still here");
        assertThat(stayingSocket.closeCode).isNotDone();
        exchange(HttpMethod.DELETE, "/api/v1/platform/users/" + staying.id(), adminToken(), null);
    }

    @Test
    void aDeletedProjectDisconnectsItsSessionsAndNobodyElses() throws Exception {
        LiveSocket inDeleted = connect(owner, project);
        LiveSocket inOther = connect(owner, other);
        String name = jdbc.queryForObject("SELECT name FROM projects WHERE id = ?", String.class, project.projectId());

        assertThat(exchange(HttpMethod.DELETE, "/api/v1/projects/" + project.projectId() + "?confirm_name=" + name,
                owner.token(), null).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        assertThat(inDeleted.closeCode.get(10, TimeUnit.SECONDS)).isEqualTo(ACCESS_LOST);
        inApp.sendTest(owner.id(), text("still here"), text("still here"));
        inOther.awaitMessage("still here");
        assertThat(inOther.closeCode).isNotDone();
    }

    @Test
    void thePeriodicCheckClosesSessionsWhoseAnnouncementWasLost() throws Exception {
        User member = tenants.projectMember(project, "VIEWER");
        LiveSocket socket = connect(member, project);
        LiveSocket ownersSocket = connect(owner, project);
        tenants.removeFromProject(member, project); // straight in the table: nobody is told

        ScheduledTask check = scheduledTasks.getScheduledTasks().stream()
                .filter(task -> task.toString().contains("SessionAccessGuard.recheckAll")).findFirst().orElseThrow();
        // A fixed delay would put it on the one thread that also runs the heartbeat.
        assertThat(check.getTask()).isInstanceOf(FixedRateTask.class);
        check.getTask().getRunnable().run();

        assertThat(socket.closeCode.get(10, TimeUnit.SECONDS)).isEqualTo(ACCESS_LOST);
        assertThat(ownersSocket.closeCode).isNotDone();
    }

    @Test
    void twentyFirstConnectionOfOneUserIsRefusedWhileAnotherUserConnectsAndClosingFreesAPlace() throws Exception {
        User otherUser = tenants.projectMember(project, "VIEWER");
        java.util.List<LiveSocket> opened = new java.util.ArrayList<>();
        for (int i = 0; i < 20; i++) {
            opened.add(connect(owner, project));
        }

        // 21st connection for the same user is refused with 429, while another user connects.
        assertThat(handshakeStatus(owner, "?project=" + project.projectId())).isEqualTo(429);
        LiveSocket otherSocket = connect(otherUser, project);
        assertThat(otherSocket.closeCode).isNotDone();

        // Closing one frees a place for the first user.
        opened.getFirst().abort();
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(10))
                .until(() -> wsHandler.getActiveConnectionCountForUser(owner.id()) < 20);
        LiveSocket replacement = connect(owner, project);
        assertThat(replacement.closeCode).isNotDone();
    }

    private static String marker() {
        return "Live" + UUID.randomUUID().toString().replace("-", "");
    }

    private static TenantScope defaultProject() {
        return new TenantScope(1L, DEFAULT_PROJECT, false);
    }

    /** Through the user API, which is what announces membership changes. */
    private User createDefaultProjectViewer() {
        String username = "live-" + UUID.randomUUID().toString().substring(0, 8);
        ResponseEntity<JsonNode> created = exchange(HttpMethod.POST, "/api/v1/platform/users", adminToken(),
                Map.of("username", username, "role", "VIEWER", "password", "initial-pass-1"));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long id = created.getBody().at("/data/id").asLong();
        return new User(id, username, jwt.generateToken(id, username, List.of("VIEWER")));
    }

    private ProjectSource createSource(TenantScope target) {
        ResponseEntity<JsonNode> created = exchangeInProject(target.projectId(), HttpMethod.POST, "/api/v1/sources",
                owner.token(), Map.of("name", "live-" + UUID.randomUUID(), "type", "HTTP", "config", "{}", "enabled", true));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return new ProjectSource(created.getBody().at("/data/id").asLong(), target);
    }

    private void createPatternRule(TenantScope target, String name, String pattern) {
        assertThat(exchangeInProject(target.projectId(), HttpMethod.POST, "/api/v1/alarms/rules", owner.token(),
                Map.of("name", name, "type", "PATTERN", "severity", "ERROR", "pattern", pattern)).getStatusCode())
                .isEqualTo(HttpStatus.CREATED);
    }

    private void sendError(ProjectSource source, String marker) throws Exception {
        String message = "java.lang.IllegalStateException: " + marker + "\n\tat com.example." + marker + ".run(X.java:1)";
        producer.send(fromSource(source, LogEventDto.builder()
                .id(UUID.randomUUID().toString()).source("it").serviceName("live").severity(Severity.ERROR)
                .message(message).rawLine(message).timestamp(Instant.now()).build())).get(10, TimeUnit.SECONDS);
    }

    private int handshakeStatus(User user, String query) {
        return sockets.handshakeStatus(user, query);
    }

    private LiveSocket connect(User user, TenantScope target) throws Exception {
        return sockets.connect(user, target);
    }

    private static LocalizedText text(String both) {
        return new LocalizedText(both, null);
    }
}
