package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.faultlens.api.it.TenantFixture.User;
import com.faultlens.api.notification.ProjectAudienceLoader;
import com.faultlens.api.notification.Recipient;
import com.faultlens.api.notification.SlackChannel;
import com.faultlens.api.repository.AlarmRepository;
import com.faultlens.api.security.JwtService;
import com.faultlens.api.service.AlarmDispatcherService;
import com.faultlens.api.service.AlarmNotifier;
import com.faultlens.api.service.SlackNotificationService;
import com.faultlens.common.dto.AnalysisResultDto;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.common.tenant.TenantScope;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * P11 / 7 acceptance: an alarm reaches the people of its project and nobody else. From the raised
 * alarm to the Slack call, with the real recipients query; only the HTTP call is replaced.
 */
class AlarmNotifierIT extends AbstractIntegrationTest {
    private final JdbcTemplate jdbc = ownerJdbc();
    @Autowired
    private JwtService jwt;
    @Autowired
    private ProjectAudienceLoader audiences;
    @Autowired
    private AlarmRepository alarms;

    private final SlackNotificationService slack = mock(SlackNotificationService.class);
    private AlarmDispatcherService dispatcher;
    private TenantFixture tenants;
    private TenantScope project;

    @BeforeEach
    void setUp() {
        tenants = new TenantFixture(jdbc, jwt);
        project = tenants.project(tenants.workspace());
        when(slack.sendNotification(anyString(), anyString())).thenReturn(true);
        dispatcher = new AlarmDispatcherService(alarms,
                new AlarmNotifier(audiences, List.of(), List.of(new SlackChannel(slack)), 1, 0, 20));
    }

    @AfterEach
    void cleanUp() {
        tenants.cleanUp();
    }

    @Test
    void alarmReachesOnlyProjectMembers() {
        User member = withSlack(tenants.projectMember(project, "VIEWER"));
        withSlack(tenants.projectMember(tenants.project(tenants.workspace()), "EDITOR")); // the other workspace
        withSlack(tenants.workspaceMember(project.workspaceId(), "MEMBER")); // of the workspace, not of the project
        withSlack(tenants.user("ADMIN"));

        raiseAlarm();

        verify(slack).sendNotification(eq(slackOf(member)), contains("disk full"));
        verifyNoMoreInteractions(slack);
    }

    @Test
    void aRemovedMemberIsToldNothing() {
        User member = withSlack(tenants.projectMember(project, "EDITOR"));
        tenants.removeFromProject(member, project);

        raiseAlarm();

        verifyNoInteractions(slack);
    }

    /** The project comes from the caller; what else the thread works on does not matter. */
    @Test
    void theAudienceIsTheOneOfTheGivenProject() {
        User member = withSlack(tenants.projectMember(project, "VIEWER"));
        User workspaceAdmin = withSlack(tenants.workspaceMember(project.workspaceId(), "ADMIN"));
        TenantScope other = tenants.project(tenants.workspace());

        var audience = TenantContext.runAs(other.workspaceId(), other.projectId(), () -> audiences.load(project.projectId()));

        assertThat(audience.recipients()).extracting(Recipient::username)
                .containsExactly(member.username(), workspaceAdmin.username());
        assertThat(audience.projectName()).isEqualTo(jdbc.queryForObject("select w.name || ' / ' || p.name "
                + "from projects p join workspaces w on w.id = p.workspace_id where p.id = ?", String.class, project.projectId()));
    }

    /** The language comes with the recipients query: the user's own, else the installation's. */
    @Test
    void everyRecipientIsWrittenToInTheirOwnLanguageOrTheInstallations() {
        User english = withSlack(tenants.projectMember(project, "VIEWER"));
        User turkish = withSlack(tenants.projectMember(project, "VIEWER"));
        User undecided = withSlack(tenants.projectMember(project, "VIEWER"));
        jdbc.update("update users set locale = 'en' where id = ?", english.id());
        jdbc.update("update users set locale = 'tr' where id = ?", turkish.id());
        String installation = jdbc.queryForObject("select language from system_settings order by id limit 1",
                String.class);
        try {
            jdbc.update("update system_settings set language = 'en'");

            assertThat(audiences.load(project.projectId()).recipients())
                    .extracting(Recipient::username, Recipient::locale)
                    .containsExactly(tuple(english.username(), "en"), tuple(turkish.username(), "tr"),
                            tuple(undecided.username(), "en"));
            raiseAlarm();
        } finally {
            jdbc.update("update system_settings set language = ?", installation);
        }

        verify(slack).sendNotification(eq(slackOf(english)), contains("Project: "));
        verify(slack).sendNotification(eq(slackOf(turkish)), contains("Proje: "));
        verify(slack).sendNotification(eq(slackOf(undecided)), contains("Error analysis (Group ID: 2)"));
    }

    private void raiseAlarm() {
        TenantContext.runAs(project.workspaceId(), project.projectId(), () -> dispatcher.dispatchAlarm(
                AnalysisResultDto.builder().id(1L).logGroupId(2L).rootCause("disk full").suggestion("clean up")
                        .confidenceScore(0.9).build()));
    }

    private User withSlack(User user) {
        jdbc.update("insert into notification_settings (user_id, slack_enabled, slack_webhook) values (?, true, ?)",
                user.id(), slackOf(user));
        return user;
    }

    private static String slackOf(User user) {
        return "https://hooks.slack.com/services/" + user.username();
    }
}
