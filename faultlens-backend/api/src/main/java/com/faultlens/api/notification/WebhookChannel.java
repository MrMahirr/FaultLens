package com.faultlens.api.notification;

import com.faultlens.api.model.AlarmChannel;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Generic webhook: a JSON POST to each opted-in user's URL (P07).
 *
 * <pre>{"event":"alarm","title":"...","message":"...","severity":"ERROR","at":"...","url":"..."}</pre>
 *
 * <p>Any role may configure a webhook for themselves, so URLs go through {@link WebhookUrls}
 * (https, public addresses only) at save time, and at send time {@link WebhookHttpClient} resolves
 * DNS once per connection, rejects any non-public answer, ignores redirects/proxies/cookies, reads
 * only the status line under a 10 s total deadline, and hard-closes the connection.
 */
@Slf4j
@Component
public class WebhookChannel implements PersonalChannel, DisposableBean {
    private static final Map<String, String> HEADERS = Map.of("User-Agent", "FaultLens-Webhook/1");

    private final ObjectMapper objectMapper;
    private final boolean allowPrivateHosts;
    private final String appUrl;
    private final WebhookHttpClient httpClient;

    @Autowired
    public WebhookChannel(ObjectMapper objectMapper,
                          @Value("${faultlens.notifications.webhook.allow-private-hosts:false}") boolean allowPrivateHosts,
                          @Value("${faultlens.notifications.app-url:http://localhost:3000}") String appUrl) {
        this(objectMapper, allowPrivateHosts, appUrl, new WebhookHttpClient(allowPrivateHosts));
    }

    WebhookChannel(ObjectMapper objectMapper,
                   boolean allowPrivateHosts,
                   String appUrl,
                   WebhookHttpClient httpClient) {
        this.objectMapper = objectMapper;
        this.allowPrivateHosts = allowPrivateHosts;
        this.appUrl = appUrl;
        this.httpClient = httpClient;
    }

    @Override
    public AlarmChannel type() {
        return AlarmChannel.WEBHOOK;
    }

    @Override
    public boolean accepts(Recipient recipient) {
        var settings = recipient.settings();
        return settings.isWebhookEnabled() && settings.getWebhookUrl() != null && !settings.getWebhookUrl().isBlank();
    }

    @Override
    public boolean send(Notification notification, Recipient recipient) {
        return post(recipient.settings().getWebhookUrl(), notification, recipient.locale());
    }

    public boolean isAllowed(String url) {
        return url != null && WebhookUrls.isAllowed(url, allowPrivateHosts);
    }

    /** One POST in the given language; false when the URL is not allowed, unreachable or answers non-2xx. */
    public boolean post(String url, Notification notification, String language) {
        if (url == null || !WebhookUrls.hasAllowedSyntax(url, allowPrivateHosts)) {
            log.warn("Refusing to call a webhook that is not a public https URL");
            return false;
        }
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("event", "alarm");
            payload.put("title", notification.title().in(language));
            payload.put("message", notification.message().in(language));
            payload.put("severity", notification.severity());
            payload.put("at", notification.at().toString());
            payload.put("url", appUrl + "/alarms");
            String body = objectMapper.writeValueAsString(payload);
            int status = httpClient.postJson(url.trim(), body, HEADERS);
            if (status >= 200 && status < 300) {
                return true;
            }
            log.warn("Webhook answered HTTP {}", status);
            return false;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception ex) {
            log.warn("Webhook call failed: {}", ex.getMessage());
            return false;
        }
    }

    @Override
    public void destroy() {
        httpClient.close();
    }
}
