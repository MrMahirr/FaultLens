package com.faultlens.api.service;

import com.faultlens.api.notification.WebhookHttpClient;
import java.util.Map;
import java.util.function.Predicate;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

@Slf4j
@Service
public class SlackNotificationService implements DisposableBean {

    private final WebhookHttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final Predicate<String> urlAllowed;

    @Autowired
    public SlackNotificationService(ObjectMapper objectMapper) {
        this(objectMapper, new WebhookHttpClient(false), SlackWebhookUrls::isAllowed);
    }

    SlackNotificationService(ObjectMapper objectMapper, WebhookHttpClient httpClient, Predicate<String> urlAllowed) {
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
        this.urlAllowed = urlAllowed;
    }

    /**
     * Sends a message to the specified Slack Webhook URL.
     *
     * @param webhookUrl The Slack Webhook URL
     * @param message    The message to send
     * @return true if successful, false otherwise
     */
    public boolean sendNotification(String webhookUrl, String message) {
        if (webhookUrl == null || webhookUrl.isBlank()) {
            log.warn("Slack webhook URL is empty, skipping notification.");
            return false;
        }
        // Checked at send time as well, so webhooks stored before validation existed are covered.
        if (!urlAllowed.test(webhookUrl)) {
            log.warn("Refusing to send Slack notification to a non-Slack URL.");
            return false;
        }

        try {
            String payload = objectMapper.writeValueAsString(Map.of("text", message));
            int status = httpClient.postJson(webhookUrl.trim(), payload, Map.of());
            if (status >= 200 && status < 300) {
                log.info("Successfully sent Slack notification.");
                return true;
            } else {
                log.error("Failed to send Slack notification. Status: {}", status);
                return false;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.error("Interrupted while sending Slack notification", e);
            return false;
        } catch (Exception e) {
            log.error("Exception while sending Slack notification", e);
            return false;
        }
    }

    @Override
    public void destroy() {
        httpClient.close();
    }
}
