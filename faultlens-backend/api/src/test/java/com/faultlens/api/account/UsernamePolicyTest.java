package com.faultlens.api.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.faultlens.common.exception.FaultLensException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class UsernamePolicyTest {
    @Test
    void normalizesValidUsernamesToLowerCase() {
        assertThat(UsernamePolicy.normalizeAndValidate("  Alice.Dev_01-x ")).isEqualTo("alice.dev_01-x");
        assertThat(UsernamePolicy.normalizeAndValidate("9ab")).isEqualTo("9ab");
        assertThat(UsernamePolicy.normalizeAndValidate("a" + "b".repeat(49))).hasSize(50);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "   ",
            "ab",
            ".alice",
            "_alice",
            "-alice",
            "alice@corp.com",
            "alice bob",
            "alice!",
            "şule"
    })
    void rejectsUsernamesOutsideA5Rule(String candidate) {
        assertThatThrownBy(() -> UsernamePolicy.normalizeAndValidate(candidate))
                .isInstanceOf(FaultLensException.class)
                .hasFieldOrPropertyWithValue("errorCode", "INVALID_USERNAME");
    }

    @Test
    void rejectsUsernameOverFiftyCharacters() {
        String tooLong = "a" + "b".repeat(50);
        assertThatThrownBy(() -> UsernamePolicy.normalizeAndValidate(tooLong))
                .isInstanceOf(FaultLensException.class)
                .hasFieldOrPropertyWithValue("errorCode", "INVALID_USERNAME");
    }

    @ParameterizedTest
    @ValueSource(strings = {"admin", "ADMIN", "root", "system", "support", "faultlens", "api-key",
            "deleted-12", "Deleted-7-ab12cd34", "deleted-anything"})
    void rejectsReservedUsernames(String reserved) {
        assertThat(UsernamePolicy.isValid(reserved.toLowerCase(java.util.Locale.ROOT))).isFalse();
        assertThatThrownBy(() -> UsernamePolicy.normalizeAndValidate(reserved))
                .isInstanceOf(FaultLensException.class)
                .hasFieldOrPropertyWithValue("errorCode", "RESERVED_USERNAME");
    }
}
