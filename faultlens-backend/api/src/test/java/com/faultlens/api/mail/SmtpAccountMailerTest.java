package com.faultlens.api.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import com.faultlens.api.service.SystemSettingsService;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mock.env.MockEnvironment;

class SmtpAccountMailerTest {

    @SuppressWarnings("unchecked")
    private static ObjectProvider<JavaMailSender> providerOf(JavaMailSender sender) {
        ObjectProvider<JavaMailSender> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(sender);
        return provider;
    }

    private static SystemSettingsService defaultLanguage(String code) {
        SystemSettingsService settings = mock(SystemSettingsService.class);
        when(settings.getDefaultLanguageCode()).thenReturn(code);
        return settings;
    }

    private static MimeMessage deliver(AccountMailEvent event, SystemSettingsService settings) throws Exception {
        JavaMailSender sender = mock(JavaMailSender.class);
        MimeMessage mime = new MimeMessage(Session.getInstance(new Properties()));
        when(sender.createMimeMessage()).thenReturn(mime);
        new AccountMailDispatcher(
                new AccountMailExecutor(new SyncTaskExecutor()),
                providerOf(sender),
                new MailTemplates("https://app.faultlens.example"),
                settings,
                new SimpleMeterRegistry(),
                "localhost",
                "FaultLens <noreply@faultlens.example>").onAccountMail(event);
        return mime;
    }

    @Test
    void mailToAUserWhoNeverChoseALanguageUsesTheInstanceLanguage() throws Exception {
        AccountMailEvent event = AccountMailEvent.resetPassword("alice@example.com", "alice", "tok-1", null);

        assertThat(deliver(event, defaultLanguage("en")).getSubject()).contains("Reset your password");
        assertThat(deliver(event, defaultLanguage("tr")).getSubject()).doesNotContain("Reset your password");
    }

    @Test
    void theRecipientsOwnLanguageWinsOverTheInstanceLanguage() throws Exception {
        AccountMailEvent english = AccountMailEvent.resetPassword("alice@example.com", "alice", "tok-1", "en");

        assertThat(deliver(english, defaultLanguage("tr")).getSubject()).contains("Reset your password");
    }

    @Test
    void mailStillGoesOutInTheTemplateDefaultWhenTheInstanceLanguageCannotBeRead() throws Exception {
        SystemSettingsService broken = mock(SystemSettingsService.class);
        when(broken.getDefaultLanguageCode()).thenThrow(new IllegalStateException("db down"));
        AccountMailEvent event = AccountMailEvent.resetPassword("alice@example.com", "alice", "tok-1", null);

        MimeMessage mime = deliver(event, broken);

        assertThat(mime.getSubject()).isNotBlank().doesNotContain("Reset your password");
    }

    @Test
    void isConfiguredRequiresNonBlankHostAndMailSenderBean() {
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        JavaMailSender sender = mock(JavaMailSender.class);
        MockEnvironment env = new MockEnvironment();

        assertThat(new SmtpAccountMailer(publisher, providerOf(sender), "localhost", "https://app.example", env).isConfigured()).isTrue();
        assertThat(new SmtpAccountMailer(publisher, providerOf(sender), "", "https://app.example", env).isConfigured()).isFalse();
        assertThat(new SmtpAccountMailer(publisher, providerOf(sender), "   ", "https://app.example", env).isConfigured()).isFalse();
        assertThat(new SmtpAccountMailer(publisher, providerOf(null), "localhost", "https://app.example", env).isConfigured()).isFalse();
    }

    @Test
    void logsStartupWarningWhenSmtpIsUnconfigured() {
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        SmtpAccountMailer mailer = new SmtpAccountMailer(
                publisher, providerOf(null), "", "http://localhost:3000", new MockEnvironment());
        Logger logger = (Logger) LoggerFactory.getLogger(SmtpAccountMailer.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            mailer.warnOnStartupConfiguration();
            assertThat(appender.list).anySatisfy(event ->
                    assertThat(event.getFormattedMessage()).contains("SMTP_HOST is not configured"));
            assertThat(appender.list).noneSatisfy(event ->
                    assertThat(event.getFormattedMessage()).contains("APP_URL"));
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void logsStartupWarningInNonDevProfileWhenAppUrlIsLocalhostOrUnsetWhileSmtpConfigured() {
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        JavaMailSender sender = mock(JavaMailSender.class);
        Logger logger = (Logger) LoggerFactory.getLogger(SmtpAccountMailer.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            // Prod/default profile + localhost -> WARN
            MockEnvironment prodEnv = new MockEnvironment();
            prodEnv.setActiveProfiles("prod");
            new SmtpAccountMailer(publisher, providerOf(sender), "smtp.example.com", "http://localhost:3000", prodEnv)
                    .warnOnStartupConfiguration();
            assertThat(appender.list).anySatisfy(event ->
                    assertThat(event.getFormattedMessage()).contains("APP_URL").contains("localhost"));

            // Prod/default profile + empty APP_URL -> WARN
            appender.list.clear();
            new SmtpAccountMailer(publisher, providerOf(sender), "smtp.example.com", "", prodEnv)
                    .warnOnStartupConfiguration();
            assertThat(appender.list).anySatisfy(event ->
                    assertThat(event.getFormattedMessage()).contains("APP_URL").contains("<empty>"));

            // Dev/test profile + localhost -> NO WARN
            appender.list.clear();
            MockEnvironment devEnv = new MockEnvironment();
            devEnv.setActiveProfiles("dev");
            new SmtpAccountMailer(publisher, providerOf(sender), "mailpit", "http://localhost:3000", devEnv)
                    .warnOnStartupConfiguration();
            assertThat(appender.list).isEmpty();

            // Prod profile + public HTTPS URL -> NO WARN
            appender.list.clear();
            new SmtpAccountMailer(publisher, providerOf(sender), "smtp.example.com", "https://app.faultlens.com", prodEnv)
                    .warnOnStartupConfiguration();
            assertThat(appender.list).isEmpty();
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void dispatcherSendsMultipartMailAndIncrementsSentMetric() throws Exception {
        JavaMailSender sender = mock(JavaMailSender.class);
        MimeMessage mime = new MimeMessage(Session.getInstance(new Properties()));
        when(sender.createMimeMessage()).thenReturn(mime);
        SimpleMeterRegistry meters = new SimpleMeterRegistry();

        AccountMailDispatcher dispatcher = new AccountMailDispatcher(
                new AccountMailExecutor(new SyncTaskExecutor()),
                providerOf(sender),
                new MailTemplates("https://app.faultlens.example"),
                defaultLanguage("tr"),
                meters,
                "localhost",
                "FaultLens <noreply@faultlens.example>");

        dispatcher.onAccountMail(AccountMailEvent.resetPassword("alice@example.com", "alice", "secret-tok-123", "en"));

        verify(sender).send(mime);
        assertThat(mime.getSubject()).contains("Reset your password");
        assertThat(meters.counter(AccountMailDispatcher.METRIC_SENT, "kind", "reset_password").count())
                .isEqualTo(1.0);
    }

    @Test
    void deliveryFailureLogsMaskedRecipientWithoutRawEmailOrTokenAndIncrementsFailedMetric() {
        JavaMailSender sender = mock(JavaMailSender.class);
        MimeMessage mime = new MimeMessage(Session.getInstance(new Properties()));
        when(sender.createMimeMessage()).thenReturn(mime);
        doThrow(new MailSendException("SMTP 550 rejected alice@example.com for token=secret-tok-999"))
                .when(sender).send(any(MimeMessage.class));
        SimpleMeterRegistry meters = new SimpleMeterRegistry();

        AccountMailDispatcher dispatcher = new AccountMailDispatcher(
                new AccountMailExecutor(new SyncTaskExecutor()),
                providerOf(sender),
                new MailTemplates("https://app.faultlens.example"),
                defaultLanguage("tr"),
                meters,
                "localhost",
                "FaultLens <noreply@faultlens.example>");

        Logger logger = (Logger) LoggerFactory.getLogger(AccountMailDispatcher.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            assertThatCode(() -> dispatcher.onAccountMail(
                    AccountMailEvent.resetPassword("alice@example.com", "alice", "secret-tok-999", "tr")))
                    .doesNotThrowAnyException();

            String combined = appender.list.stream()
                    .map(ILoggingEvent::getFormattedMessage)
                    .reduce("", (a, b) -> a + "\n" + b);
            assertThat(combined)
                    .contains("a***@e***.com")
                    .contains("MailSendException")
                    .doesNotContain("alice@example.com")
                    .doesNotContain("secret-tok-999");
            assertThat(meters.counter(AccountMailDispatcher.METRIC_FAILED, "kind", "reset_password").count())
                    .isEqualTo(1.0);
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void queueOverflowDropsMailIncrementsMetricAndNeverBlocksOrThrows() {
        TaskExecutor rejectingExecutor = task -> {
            throw new TaskRejectedException("queue full");
        };
        JavaMailSender sender = mock(JavaMailSender.class);
        SimpleMeterRegistry meters = new SimpleMeterRegistry();

        AccountMailDispatcher dispatcher = new AccountMailDispatcher(
                new AccountMailExecutor(rejectingExecutor),
                providerOf(sender),
                new MailTemplates("https://app.faultlens.example"),
                defaultLanguage("tr"),
                meters,
                "localhost",
                "FaultLens <noreply@faultlens.example>");

        Logger logger = (Logger) LoggerFactory.getLogger(AccountMailDispatcher.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            assertThatCode(() -> dispatcher.onAccountMail(
                    AccountMailEvent.verifyEmail("bob@example.com", "bob", "secret-verify-tok", "en")))
                    .doesNotThrowAnyException();

            assertThat(meters.counter(AccountMailDispatcher.METRIC_DROPPED, "kind", "verify_email").count())
                    .isEqualTo(1.0);
            String combined = appender.list.stream()
                    .map(ILoggingEvent::getFormattedMessage)
                    .reduce("", (a, b) -> a + "\n" + b);
            assertThat(combined)
                    .contains("b***@e***.com")
                    .doesNotContain("bob@example.com")
                    .doesNotContain("secret-verify-tok");
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void eventToStringMasksEmailAndOmitsToken() {
        AccountMailEvent event = AccountMailEvent.resetPassword("alice@example.com", "alice", "raw-secret-tok", "tr");
        assertThat(event.toString())
                .contains("a***@e***.com")
                .doesNotContain("alice@example.com")
                .doesNotContain("raw-secret-tok");
    }

    @Test
    void logbackConfigAppliesSameMaskingPatternToConsoleAndFileAppenders() throws IOException {
        String xml = Files.readString(Path.of("src/main/resources/logback-spring.xml"), StandardCharsets.UTF_8);
        assertThat(xml).contains("<property name=\"MASKED_MSG\"");
        assertThat(xml).contains("${MASKED_MSG}");
        assertThat(xml).contains("<pattern>${CONSOLE_LOG_PATTERN}</pattern>");
        assertThat(xml).contains("<pattern>${FILE_LOG_PATTERN}</pattern>");
        assertThat(xml).doesNotContain("%msg%n");
    }
}
