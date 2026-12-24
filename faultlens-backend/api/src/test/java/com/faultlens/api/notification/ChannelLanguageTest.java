package com.faultlens.api.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faultlens.api.model.NotificationSettings;
import com.faultlens.api.service.SlackNotificationService;
import com.faultlens.common.text.LocalizedText;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.ObjectMapper;

/** Slack and webhook messages are written in the recipient's language (e-mail: {@link EmailChannelTest}). */
class ChannelLanguageTest {
    private static final Notification ALARM = Notification.of(
            new LocalizedText("Disk doldu", "Disk is full"), new LocalizedText("Grup ID: 1", "Group ID: 1"))
            .inProject("Acme / Shop");
    private static final String URL = "https://93.184.216.34/hook";

    @ParameterizedTest
    @CsvSource(nullValues = "null", value = {
        "tr, Disk doldu, Proje: Acme / Shop, Grup ID: 1",
        "null, Disk doldu, Proje: Acme / Shop, Grup ID: 1",
        "en, Disk is full, Project: Acme / Shop, Group ID: 1",
    })
    void slackAndWebhookSpeakTheRecipientsLanguage(String locale, String title, String project, String message)
            throws Exception {
        Recipient recipient = new Recipient("ayse", null, locale,
                NotificationSettings.builder().slackWebhook("https://hooks.slack.com/a").webhookUrl(URL).build());
        SlackNotificationService slack = mock(SlackNotificationService.class);
        WebhookHttpClient http = mock(WebhookHttpClient.class);
        when(http.postJson(anyString(), anyString(), any())).thenReturn(200);

        new SlackChannel(slack).send(ALARM, recipient);
        boolean posted = new WebhookChannel(new ObjectMapper(), false, "https://faultlens.example.com", http)
                .send(ALARM, recipient);

        verify(slack).sendNotification("https://hooks.slack.com/a", title + "\n" + project + "\n" + message);
        assertThat(posted).isTrue();
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(http).postJson(anyString(), body.capture(), any());
        Map<?, ?> payload = new ObjectMapper().readValue(body.getValue(), Map.class);
        // The shape of the payload is a public contract: the same keys in every language.
        assertThat(payload.keySet().stream().map(Object::toString))
                .containsExactly("event", "title", "message", "severity", "at", "url");
        assertThat(payload.get("title")).isEqualTo(title);
        assertThat(payload.get("message")).isEqualTo(project + "\n" + message);
    }
}
