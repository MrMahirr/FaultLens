package com.faultlens.api.account;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class IdentityHasherTest {
    @Test
    void pseudonymIsKeyedNormalizedAndNotAPlainSha256() {
        IdentityHasher hasher = new IdentityHasher("pepper-one");

        String value = hasher.pseudonym("Alice@Example.Test");
        assertThat(value).hasSize(64).isEqualTo(hasher.pseudonym("  alice@example.test "));
        assertThat(value).isNotEqualTo(AuthTokenService.hash("alice@example.test"));
        assertThat(value).isNotEqualTo(new IdentityHasher("pepper-two").pseudonym("alice@example.test"));
    }

    @Test
    void fallsBackToAValueDerivedFromTheJwtSecretAndIsStableAcrossInstances() {
        MockEnvironment env = new MockEnvironment();
        IdentityHasher first = new IdentityHasher("", "jwt-secret-value-0123456789abcdef0123456789", env);
        IdentityHasher second = new IdentityHasher("", "jwt-secret-value-0123456789abcdef0123456789", env);
        IdentityHasher other = new IdentityHasher("", "another-jwt-secret-0123456789abcdef012345", env);

        assertThat(first.pseudonym("u")).isEqualTo(second.pseudonym("u")).isNotEqualTo(other.pseudonym("u"));
        // The explicit pepper wins over the JWT secret.
        assertThat(new IdentityHasher("explicit", "jwt-secret-value-0123456789abcdef0123456789", env).pseudonym("u"))
                .isEqualTo(new IdentityHasher("explicit").pseudonym("u"));
    }
}
