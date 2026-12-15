package com.faultlens.api.account;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.faultlens.common.exception.FaultLensException;
import org.junit.jupiter.api.Test;

class PasswordPolicyTest {
    @Test
    void acceptsPasswordsBetweenEightCharsAndSeventyTwoUtf8Bytes() {
        assertThatCode(() -> PasswordPolicy.validate("12345678")).doesNotThrowAnyException();
        assertThatCode(() -> PasswordPolicy.validate("a".repeat(72))).doesNotThrowAnyException();
        // 36 two-byte Turkish characters == exactly 72 UTF-8 bytes.
        assertThatCode(() -> PasswordPolicy.validate("ş".repeat(36))).doesNotThrowAnyException();
    }

    @Test
    void rejectsPasswordsShorterThanEightCharacters() {
        assertThatThrownBy(() -> PasswordPolicy.validate("1234567"))
                .isInstanceOf(FaultLensException.class)
                .hasFieldOrPropertyWithValue("errorCode", "PASSWORD_TOO_SHORT");

        assertThatThrownBy(() -> PasswordPolicy.validate(null))
                .isInstanceOf(FaultLensException.class)
                .hasFieldOrPropertyWithValue("errorCode", "PASSWORD_TOO_SHORT");
    }

    @Test
    void turkishPasswordOver72BytesIsRejected() {
        // 40 chars in UTF-16, but 80 bytes in UTF-8 (exceeds BCrypt's 72-byte limit).
        String turkishPassword = "ş".repeat(40);
        assertThatThrownBy(() -> PasswordPolicy.validate(turkishPassword))
                .isInstanceOf(FaultLensException.class)
                .hasFieldOrPropertyWithValue("errorCode", "PASSWORD_TOO_LONG");
    }

    @Test
    void rejectsAsciiPasswordOver72Bytes() {
        assertThatThrownBy(() -> PasswordPolicy.validate("a".repeat(73)))
                .isInstanceOf(FaultLensException.class)
                .hasFieldOrPropertyWithValue("errorCode", "PASSWORD_TOO_LONG");
    }
}
