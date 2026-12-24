package com.faultlens.api.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

class JwtServiceTest {
    private static final String SECRET = "faultlens-test-secret-needs-at-least-256-bits-value";

    @Test
    void generatesValidTokenAndExtractsUsername() {
        JwtService jwtService = new JwtService(SECRET, 60_000);

        String token = jwtService.generateToken(42L, "admin", List.of("ADMIN"));

        assertThat(jwtService.validateToken(token)).isTrue();
        assertThat(jwtService.extractUsername(token)).isEqualTo("admin");
        assertThat(jwtService.parse(token).get("roles", List.class)).contains("ADMIN");
    }

    @Test
    void subjectIsTheUserId() {
        JwtService jwtService = new JwtService(SECRET, 60_000);

        String token = jwtService.generateToken(42L, "ali", List.of("ADMIN"));

        assertThat(jwtService.parse(token).getSubject()).isEqualTo("42");
        assertThat(jwtService.parse(token).get("username", String.class)).isEqualTo("ali");
    }

    @Test
    void rejectsInvalidToken() {
        JwtService jwtService = new JwtService(SECRET, 60_000);

        assertThat(jwtService.validateToken("invalid-token")).isFalse();
    }

    @Test
    void refusesToStartWithThePublishedExampleSecret() {
        for (String published : List.of(
                "faultlens-secret-change-in-production-needs-256-bits-minimum",
                "loglens-secret-change-in-production-needs-256-bits-minimum")) {
            assertThatThrownBy(() -> new JwtService(published, 60_000))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("example value");
        }
    }

    @Test
    void refusesToStartWithShortSecret() {
        assertThatThrownBy(() -> new JwtService("too-short-secret", 60_000))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("at least 32 bytes");
    }

    @Test
    void generatesRandomKeyWhenSecretIsNotConfigured() {
        JwtService first = new JwtService("", 60_000);
        JwtService second = new JwtService(null, 60_000);

        String token = first.generateToken(1L, "admin", List.of("ADMIN"));

        assertThat(first.validateToken(token)).isTrue();
        // random per instance: nobody (including another instance) can verify or forge it
        assertThat(second.validateToken(token)).isFalse();
    }
}
