package com.faultlens.api.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.faultlens.common.crypto.SecretAad;
import com.faultlens.common.crypto.SecretCipher;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer;
import org.springframework.mock.env.MockEnvironment;

/**
 * Verifies {@link SecretCipherConfig} startup behavior as deployed: no active profile (production)
 * refuses missing/dev keys, while {@code dev}/{@code local}/{@code test} allow the dev fallback key.
 */
class SecretCipherConfigTest {
    private static final String REAL_KEY_B64 = Base64.getEncoder()
            .encodeToString("0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8));
    private static final String DEV_KEY_B64 = Base64.getEncoder()
            .encodeToString("faultlens-dev-only-secrets-key!!".getBytes(StandardCharsets.UTF_8));

    @Test
    void noProfileRefusesStartupWithoutKey() {
        MockEnvironment env = new MockEnvironment();

        assertThatThrownBy(() -> bootCipher(env))
                .isInstanceOf(BeanCreationException.class)
                .hasRootCauseInstanceOf(IllegalStateException.class)
                .rootCause()
                .hasMessageContaining("SECRETS_ENCRYPTION_KEY");
    }

    @Test
    void noProfileRefusesStartupWithDevKeyAsCurrentKey() {
        MockEnvironment env = new MockEnvironment()
                .withProperty("faultlens.secrets.encryption-key", DEV_KEY_B64)
                .withProperty("faultlens.secrets.encryption-key-id", "k1");

        assertThatThrownBy(() -> bootCipher(env))
                .isInstanceOf(BeanCreationException.class)
                .hasRootCauseInstanceOf(IllegalStateException.class)
                .rootCause()
                .hasMessageContaining("development fallback");
    }

    @Test
    void noProfileRefusesDevKeyInOldKeysUnderOtherId() {
        MockEnvironment env = new MockEnvironment()
                .withProperty("faultlens.secrets.encryption-key", REAL_KEY_B64)
                .withProperty("faultlens.secrets.encryption-key-id", "k1")
                .withProperty("faultlens.secrets.encryption-old-keys", "k0:" + DEV_KEY_B64);

        assertThatThrownBy(() -> bootCipher(env))
                .isInstanceOf(BeanCreationException.class)
                .hasRootCauseInstanceOf(IllegalStateException.class)
                .rootCause()
                .hasMessageContaining("development fallback")
                .hasMessageContaining("k0");
    }

    @Test
    void noProfileAllowsDevKeyRecoveryUnderDevIdWithWarning() {
        MockEnvironment devEnv = new MockEnvironment();
        devEnv.setActiveProfiles("test");
        SecretCipher devCipher = bootCipher(devEnv);
        String aad = SecretAad.logSource(1L, "password");
        String devCiphertext = devCipher.encrypt("recovered-secret", aad);

        MockEnvironment prodEnv = new MockEnvironment()
                .withProperty("faultlens.secrets.encryption-key", REAL_KEY_B64)
                .withProperty("faultlens.secrets.encryption-key-id", "k1")
                .withProperty("faultlens.secrets.encryption-old-keys", "dev:" + DEV_KEY_B64);

        Logger logger = (Logger) LoggerFactory.getLogger(SecretCipher.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            SecretCipher recovered = bootCipher(prodEnv);
            assertThat(recovered.currentKeyId()).isEqualTo("k1");
            assertThat(recovered.decrypt(devCiphertext, aad)).isEqualTo("recovered-secret");
            assertThat(appender.list).anySatisfy(event -> {
                assertThat(event.getLevel()).isEqualTo(Level.WARN);
                assertThat(event.getFormattedMessage()).contains("dev-key recovery");
            });
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void noProfileStartsCleanlyWithValidKey() {
        MockEnvironment env = new MockEnvironment()
                .withProperty("faultlens.secrets.encryption-key", REAL_KEY_B64)
                .withProperty("faultlens.secrets.encryption-key-id", "k1");

        SecretCipher cipher = bootCipher(env);
        assertThat(cipher.currentKeyId()).isEqualTo("k1");
    }

    @ParameterizedTest
    @ValueSource(strings = {"dev", "local", "test"})
    void devLocalAndTestProfilesAllowDevFallbackKey(String profile) {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles(profile);

        SecretCipher cipher = bootCipher(env);
        assertThat(cipher.currentKeyId()).isEqualTo(SecretCipher.DEV_KEY_ID);
    }

    @Test
    void testProfileStillRefusesExplicitInvalidKey() {
        MockEnvironment env = new MockEnvironment()
                .withProperty("faultlens.secrets.encryption-key", "not-valid-base64!!!");
        env.setActiveProfiles("test");

        assertThatThrownBy(() -> bootCipher(env))
                .isInstanceOf(BeanCreationException.class)
                .hasRootCauseInstanceOf(IllegalStateException.class);
    }

    private static SecretCipher bootCipher(MockEnvironment env) {
        try (AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext()) {
            ctx.setEnvironment(env);
            ctx.register(PropertySourcesPlaceholderConfigurer.class, SecretCipherConfig.class);
            ctx.refresh();
            return ctx.getBean(SecretCipher.class);
        }
    }
}
