package com.faultlens.api.mail;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.env.MockEnvironment;

class LoggingAccountMailerTest {
    @Test
    void masksEmailAndNeverLogsTokenOutsideDevProfile() {
        MockEnvironment env = new MockEnvironment().withProperty("spring.profiles.active", "prod");
        LoggingAccountMailer mailer = new LoggingAccountMailer(env, "https://app.faultlens.com");
        Logger logger = (Logger) LoggerFactory.getLogger(LoggingAccountMailer.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            mailer.sendVerification("alice@example.com", "alice", "secret-token-value-123", "tr");
            mailer.sendAlreadyRegistered("alice@example.com", "alice", "tr");

            assertThat(appender.list).hasSize(2);
            String combined = appender.list.stream()
                    .map(ILoggingEvent::getFormattedMessage)
                    .reduce("", (a, b) -> a + "\n" + b);
            assertThat(combined).doesNotContain("secret-token-value-123");
            assertThat(combined).doesNotContain("alice@example.com");
            assertThat(combined).contains("a***@e***.com");
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void devProfileLogsMaskedVerificationLinkWithoutRawTokenOrEmail() {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("dev");
        LoggingAccountMailer mailer = new LoggingAccountMailer(env, "http://localhost:3000/");
        Logger logger = (Logger) LoggerFactory.getLogger(LoggingAccountMailer.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            mailer.sendVerification("alice@example.com", "alice", "dev-token-xyz", "en");

            assertThat(appender.list).hasSize(1);
            String message = appender.list.getFirst().getFormattedMessage();
            assertThat(message).contains("http://localhost:3000/verify-email#token=[MASKED]");
            assertThat(message).doesNotContain("dev-token-xyz");
            assertThat(message).doesNotContain("alice@example.com");
            assertThat(message).contains("a***@e***.com");
        } finally {
            logger.detachAppender(appender);
        }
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
