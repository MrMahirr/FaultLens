package com.faultlens.api.config;

import com.faultlens.common.crypto.SecretCipher;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

/**
 * Configures the application-wide {@link SecretCipher} bean (P11 / 22A).
 *
 * <p>{@code SECRETS_ENCRYPTION_KEY} is mandatory by default (including when no Spring profile is
 * active, as in production) and must decode to exactly 32 bytes. The fixed development-only
 * fallback key is allowed only when one of the {@code dev}, {@code local}, or {@code test}
 * profiles is active (matching {@code IdentityHasher} and {@code SmtpAccountMailer}).
 */
@Configuration(proxyBeanMethods = false)
public class SecretCipherConfig {
    private static final Profiles DEV_OR_TEST = Profiles.of("dev", "local", "test");

    @Bean
    SecretCipher secretCipher(
            @Value("${faultlens.secrets.encryption-key:}") String encryptionKey,
            @Value("${faultlens.secrets.encryption-key-id:k1}") String keyId,
            @Value("${faultlens.secrets.encryption-old-keys:}") String oldKeys,
            Environment environment) {
        boolean allowDevFallback = environment != null && environment.acceptsProfiles(DEV_OR_TEST);
        return SecretCipher.fromConfig(encryptionKey, keyId, oldKeys, allowDevFallback);
    }
}
