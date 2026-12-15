package com.faultlens.api.workspace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.faultlens.common.exception.FaultLensException;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SlugPolicyTest {
    @ParameterizedTest
    @ValueSource(strings = {"acme", "a1b", "123", "my-team", "a--b", "abcdefghijabcdefghijabcdefghijabcdefghij"})
    void acceptsWellFormedSlugs(String slug) {
        assertThat(SlugPolicy.requireUsable(slug)).isEqualTo(slug);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "ab", "Acme", "acme_x", "-acme", "acme corp", "ac.me", "ç-ode",
            "abcdefghijabcdefghijabcdefghijabcdefghijk"})
    void refusesMalformedSlugs(String slug) {
        assertThatThrownBy(() -> SlugPolicy.requireUsable(slug))
                .isInstanceOfSatisfying(FaultLensException.class, ex -> assertThat(ex.getErrorCode()).isEqualTo("INVALID_SLUG"));
    }

    @Test
    void refusesNullAsMalformed() {
        assertThatThrownBy(() -> SlugPolicy.requireUsable(null))
                .isInstanceOfSatisfying(FaultLensException.class, ex -> assertThat(ex.getErrorCode()).isEqualTo("INVALID_SLUG"));
    }

    @Test
    void refusesEveryReservedSlug() {
        assertThat(SlugPolicy.RESERVED).containsExactlyInAnyOrder(
                "api", "w", "login", "register", "platform", "account", "invite");
        for (String reserved : SlugPolicy.RESERVED) {
            // "w" is also too short: the format is checked first, but neither may pass.
            assertThatThrownBy(() -> SlugPolicy.requireUsable(reserved)).isInstanceOf(FaultLensException.class);
            assertThat(SlugPolicy.isUsable(reserved)).isFalse();
        }
        assertThatThrownBy(() -> SlugPolicy.requireUsable("api"))
                .isInstanceOfSatisfying(FaultLensException.class, ex -> assertThat(ex.getErrorCode()).isEqualTo("RESERVED_SLUG"));
        assertThatThrownBy(() -> SlugPolicy.requireUsable("platform"))
                .isInstanceOfSatisfying(FaultLensException.class, ex -> assertThat(ex.getErrorCode()).isEqualTo("RESERVED_SLUG"));
        assertThat(SlugPolicy.isUsable("api-2")).isTrue();
    }

    @Test
    void makesASlugFromAName() {
        assertThat(SlugPolicy.fromName("Acme Corp")).isEqualTo("acme-corp");
        assertThat(SlugPolicy.fromName("  Ödeme Servisi — v2 ")).isEqualTo("odeme-servisi-v2");
        assertThat(SlugPolicy.fromName("ığüşöç İSTANBUL")).isEqualTo("igusoc-istanbul");
        assertThat(SlugPolicy.fromName("!!!")).isEmpty();
        assertThat(SlugPolicy.fromName("a".repeat(60))).hasSize(40);
        assertThat(SlugPolicy.fromName("x".repeat(39) + " y")).isEqualTo("x".repeat(39));
    }

    @Test
    void claimsTheRequestedSlugOrOneFromTheName() {
        assertThat(SlugPolicy.claim(" my-team ", "Whatever", slug -> false)).isEqualTo("my-team");
        assertThat(SlugPolicy.claim(null, "Acme Corp", slug -> false)).isEqualTo("acme-corp");
        assertThat(SlugPolicy.claim("  ", "Acme Corp", slug -> false)).isEqualTo("acme-corp");
        assertThatThrownBy(() -> SlugPolicy.claim(null, "ab", slug -> false))
                .isInstanceOfSatisfying(FaultLensException.class, ex -> assertThat(ex.getErrorCode()).isEqualTo("INVALID_SLUG"));
    }

    @Test
    void aTakenSlugComesWithTheNextFreeOne() {
        Set<String> taken = Set.of("acme", "acme-2", "acme-3");

        assertThatThrownBy(() -> SlugPolicy.claim("acme", "Acme", taken::contains))
                .isInstanceOfSatisfying(SlugTakenException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo("SLUG_TAKEN");
                    assertThat(ex.getSuggestion()).isEqualTo("acme-4");
                });
        assertThat(SlugPolicy.suggest("acme", Set.of("acme")::contains)).isEqualTo("acme-2");
    }

    @Test
    void aSuggestionStaysWithinTheLengthLimitAndTheFormat() {
        String longest = "x".repeat(40);
        String suggestion = SlugPolicy.suggest(longest, longest::equals);

        assertThat(suggestion).hasSize(40).endsWith("-2");
        assertThat(SlugPolicy.isUsable(suggestion)).isTrue();
        assertThat(SlugPolicy.suggest("api", Set.of("api-2")::contains)).isEqualTo("api-3");
    }
}
