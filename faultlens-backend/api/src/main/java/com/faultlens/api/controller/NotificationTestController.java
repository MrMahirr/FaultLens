package com.faultlens.api.controller;

import com.faultlens.api.notification.EmailChannel;
import com.faultlens.api.notification.Notification;
import com.faultlens.api.notification.WebhookChannel;
import com.faultlens.api.security.CurrentUser;
import com.faultlens.api.security.NotificationTestRateLimiter;
import com.faultlens.api.service.InAppNotificationService;
import com.faultlens.api.service.NotificationSettingsService;
import com.faultlens.api.service.SlackNotificationService;
import com.faultlens.api.service.SlackWebhookUrls;
import com.faultlens.common.dto.ApiResponse;
import com.faultlens.common.exception.FaultLensException;
import com.faultlens.common.text.LocalizedText;
import java.security.Principal;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/settings/notifications/test")
@RequiredArgsConstructor
public class NotificationTestController {

    private final SlackNotificationService slackNotificationService;
    private final EmailChannel emailChannel;
    private final WebhookChannel webhookChannel;
    private final InAppNotificationService inAppNotificationService;
    private final NotificationSettingsService notificationSettingsService;
    private final NotificationTestRateLimiter testRateLimiter;

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record SlackTestRequest(String webhookUrl) {}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record WebhookTestRequest(String webhookUrl) {}

    @PostMapping("/slack")
    public ResponseEntity<ApiResponse<String>> testSlack(
            Principal principal,
            @RequestBody SlackTestRequest request) {
        testRateLimiter.checkLimit(principal);
        
        if (request.webhookUrl() == null || request.webhookUrl().isBlank()) {
            throw new FaultLensException("Webhook URL boş olamaz.", "INVALID_SLACK_WEBHOOK");
        }
        if (!SlackWebhookUrls.isAllowed(request.webhookUrl())) {
            throw new FaultLensException(
                    "Geçersiz Slack webhook URL'si. https://hooks.slack.com/services/... biçiminde olmalı.",
                    "INVALID_SLACK_WEBHOOK");
        }

        LocalizedText testMessage = LocalizedText.format(
                "🚀 *FaultLens Test:* %s kullanıcısı Slack entegrasyonunu test ediyor. Bağlantı başarılı!",
                "🚀 *FaultLens Test:* %s is testing the Slack integration. The connection works!",
                principal.getName());
        boolean success = slackNotificationService.sendNotification(request.webhookUrl(),
                testMessage.in(languageOf(principal)));

        if (!success) {
            throw new FaultLensException(
                    "Test mesajı gönderilemedi. Webhook URL'sini kontrol edin.", "SLACK_DELIVERY_FAILED");
        }
        return ResponseEntity.ok(ApiResponse.ok("Test mesajı başarıyla gönderildi."));
    }

    /**
     * Sends a test e-mail to the caller's own verified profile address. Arbitrary or unverified
     * recipients are not accepted: that would let any user send mail through the server's SMTP
     * account to addresses nobody confirmed.
     */
    @PostMapping("/email")
    public ResponseEntity<ApiResponse<String>> testEmail(Principal principal) {
        testRateLimiter.checkLimit(principal);
        var settings = notificationSettingsService.getByUserId(CurrentUser.require(principal).id());
        if (!settings.emailAvailable()) {
            throw new FaultLensException(
                    "Sunucuda SMTP yapılandırılmamış (SMTP_HOST). Yöneticinize başvurun.", "MAIL_NOT_CONFIGURED");
        }
        if (settings.email() == null || settings.email().isBlank()) {
            throw new FaultLensException(
                    "Profilinizde e-posta adresi yok. Ayarlar → Hesap bölümünden ekleyin.", "EMAIL_MISSING");
        }
        if (!settings.emailVerified()) {
            throw new FaultLensException(
                    "E-posta adresiniz henüz doğrulanmamış. Ayarlar → Hesap bölümünden doğrulayın.",
                    "EMAIL_NOT_VERIFIED");
        }
        boolean success = emailChannel.sendTo(settings.email(), Notification.of(
                new LocalizedText("Test e-postası", "Test e-mail"),
                LocalizedText.format(
                        "%s kullanıcısı FaultLens e-posta bildirimlerini test ediyor. "
                                + "Bu e-postayı aldıysanız SMTP yapılandırması çalışıyor.",
                        "%s is testing the FaultLens e-mail notifications. "
                                + "If you received this e-mail, the SMTP configuration works.",
                        principal.getName())), languageOf(principal));
        if (!success) {
            throw new FaultLensException(
                    "E-posta gönderilemedi. Sunucu SMTP ayarlarını kontrol edin.", "EMAIL_DELIVERY_FAILED");
        }
        return ResponseEntity.ok(ApiResponse.ok("Test e-postası " + settings.email() + " adresine gönderildi."));
    }

    @PostMapping("/webhook")
    public ResponseEntity<ApiResponse<String>> testWebhook(Principal principal, @RequestBody WebhookTestRequest request) {
        testRateLimiter.checkLimit(principal);
        if (request.webhookUrl() == null || !webhookChannel.isAllowed(request.webhookUrl())) {
            throw new FaultLensException(
                    "Webhook URL'si herkese açık bir sunucuda https:// adresi olmalı.", "INVALID_WEBHOOK_URL");
        }
        boolean success = webhookChannel.post(request.webhookUrl(), Notification.of(
                new LocalizedText("Test bildirimi", "Test notification"),
                LocalizedText.format("%s kullanıcısı FaultLens webhook entegrasyonunu test ediyor.",
                        "%s is testing the FaultLens webhook integration.", principal.getName())),
                languageOf(principal));
        if (!success) {
            throw new FaultLensException(
                    "Webhook isteği başarısız oldu (2xx yanıt alınamadı).", "WEBHOOK_DELIVERY_FAILED");
        }
        return ResponseEntity.ok(ApiResponse.ok("Webhook test isteği başarıyla gönderildi."));
    }

    @PostMapping("/push")
    public ResponseEntity<ApiResponse<String>> testPush(Principal principal) {
        testRateLimiter.checkLimit(principal);
        LocalizedText title = new LocalizedText("FaultLens Test Bildirimi", "FaultLens Test Notification");
        LocalizedText message = LocalizedText.format("%s kullanıcısı tarayıcı/uygulama içi bildirimleri test ediyor.",
                "%s is testing the browser / in-app notifications.", principal.getName());

        // Settings work without a project, so this goes to the caller only.
        inAppNotificationService.sendTest(CurrentUser.require(principal).id(), title, message);

        return ResponseEntity.ok(ApiResponse.ok("Push bildirimi WebSocket üzerinden başarıyla yayınlandı."));
    }

    private String languageOf(Principal principal) {
        return notificationSettingsService.languageOf(CurrentUser.require(principal).id());
    }
}
