package com.faultlens.api.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.faultlens.common.exception.FaultLensException;
import org.junit.jupiter.api.Test;

class EmailPolicyTest {
    @Test
    void trimsAndLowerCasesAscii() {
        assertThat(EmailPolicy.normalize("  Victim@GMail.COM ")).isEqualTo("victim@gmail.com");
    }

    @Test
    void blankIsNullAndRequiredRejectsIt() {
        assertThat(EmailPolicy.normalize(null)).isNull();
        assertThat(EmailPolicy.normalize("   ")).isNull();
        assertThatThrownBy(() -> EmailPolicy.normalizeRequired(" "))
                .isInstanceOf(FaultLensException.class)
                .hasFieldOrPropertyWithValue("errorCode", "INVALID_EMAIL");
    }

    @Test
    void rejectsAnyNonAsciiCharacterInLocalPartOrDomain() {
        // U+0130 (dotted capital I) folds to a plain i in some case-insensitive comparisons.
        for (String bad : new String[] {
            "victim@gmaİl.com", "vİctim@gmail.com", "victım@gmail.com", "victim@gümail.com",
            "a b@example.com", "a\tb@example.com"}) {
            assertThatThrownBy(() -> EmailPolicy.normalize(bad))
                    .as(bad)
                    .isInstanceOf(FaultLensException.class)
                    .hasFieldOrPropertyWithValue("errorCode", "INVALID_EMAIL");
        }
    }

    @Test
    void canonicalNeverThrowsAndIsLenientForStoredLegacyValues() {
        assertThat(EmailPolicy.canonical(" Old@Example.com ")).isEqualTo("old@example.com");
        assertThat(EmailPolicy.canonical("legacy@gümail.com")).isEqualTo("legacy@gümail.com");
        assertThat(EmailPolicy.canonical(" ")).isNull();
        assertThat(EmailPolicy.isAscii("a@b.c")).isTrue();
        assertThat(EmailPolicy.isAscii("a@bİ.c")).isFalse();
    }
}
