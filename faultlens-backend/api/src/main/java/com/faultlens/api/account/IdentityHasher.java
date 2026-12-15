package com.faultlens.api.account;

import jakarta.annotation.PostConstruct;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Locale;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

/**
 * Keyed (HMAC-SHA256) pseudonyms of e-mail addresses and usernames for Redis keys and values
 * (rate-limit counters, username reservations; P11 / 13).
 *
 * <p>A plain SHA-256 of an address could be reversed by anybody who can read Redis (or a dump of
 * it) with a dictionary of addresses. The pepper lives only in the application configuration:
 * {@code faultlens.auth.identity-pepper} ({@code FAULTLENS_IDENTITY_PEPPER}), else a value
 * derived from {@code JWT_SECRET}, else a random per-process value (keys then do not survive a
 * restart or match across instances; a WARN says so outside dev/test).
 */
@Slf4j
@Component
public class IdentityHasher {
    private static final String ALGORITHM = "HmacSHA256";
    private static final Profiles DEV_OR_TEST = Profiles.of("dev", "local", "test");

    private final byte[] pepper;
    private final boolean explicitPepper;
    private final boolean fromJwtSecret;
    private final Environment environment;

    @Autowired
    public IdentityHasher(
            @Value("${faultlens.auth.identity-pepper:}") String configuredPepper,
            @Value("${faultlens.jwt.secret:}") String jwtSecret,
            Environment environment) {
        this.environment = environment;
        if (configuredPepper != null && !configuredPepper.isBlank()) {
            this.pepper = configuredPepper.trim().getBytes(StandardCharsets.UTF_8);
            this.explicitPepper = true;
            this.fromJwtSecret = false;
        } else if (jwtSecret != null && !jwtSecret.isBlank()) {
            this.pepper = hmac(jwtSecret.trim().getBytes(StandardCharsets.UTF_8),
                    "faultlens-identity-pepper-v1".getBytes(StandardCharsets.UTF_8));
            this.explicitPepper = false;
            this.fromJwtSecret = true;
        } else {
            this.pepper = new byte[32];
            new SecureRandom().nextBytes(this.pepper);
            this.explicitPepper = false;
            this.fromJwtSecret = false;
        }
    }

    /** Test/diagnostic constructor with a fixed pepper. */
    public IdentityHasher(String pepper) {
        this.environment = null;
        this.pepper = pepper.getBytes(StandardCharsets.UTF_8);
        this.explicitPepper = true;
        this.fromJwtSecret = false;
    }

    @PostConstruct
    void warnIfNoExplicitPepper() {
        if (explicitPepper || environment == null || environment.acceptsProfiles(DEV_OR_TEST)) {
            return;
        }
        if (fromJwtSecret) {
            log.warn("FAULTLENS_IDENTITY_PEPPER is not set: deriving the identity pepper from JWT_SECRET. "
                    + "Set a dedicated FAULTLENS_IDENTITY_PEPPER (e.g. `openssl rand -base64 32`); changing it "
                    + "resets rate-limit counters and username reservations.");
        } else {
            log.warn("FAULTLENS_IDENTITY_PEPPER and JWT_SECRET are not set: using a random per-process identity "
                    + "pepper, so rate-limit counters and username reservations do not survive a restart or "
                    + "match across instances. Set FAULTLENS_IDENTITY_PEPPER.");
        }
    }

    /** Hex HMAC-SHA256 of the trimmed, lower-cased value. */
    public String pseudonym(String value) {
        String normalized = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        return HexFormat.of().formatHex(hmac(pepper, normalized.getBytes(StandardCharsets.UTF_8)));
    }

    private static byte[] hmac(byte[] key, byte[] data) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(key, ALGORITHM));
            return mac.doFinal(data);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException(ALGORITHM + " unavailable", ex);
        }
    }
}
