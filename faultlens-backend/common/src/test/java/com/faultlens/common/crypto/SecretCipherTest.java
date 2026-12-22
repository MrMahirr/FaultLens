package com.faultlens.common.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SecretCipherTest {
    private static final byte[] KEY_1 = "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8);
    private static final byte[] KEY_2 = "fedcba9876543210fedcba9876543210".getBytes(StandardCharsets.UTF_8);
    private static final String KEY_1_B64 = Base64.getEncoder().encodeToString(KEY_1);
    private static final String KEY_2_B64 = Base64.getEncoder().encodeToString(KEY_2);
    private static final String AAD = SecretAad.logSource(42L, "password");

    @Test
    void roundTripEncryptsAndDecryptsPlaintextIncludingUnicodeMultilineAndEmpty() {
        SecretCipher cipher = new SecretCipher("k1", KEY_1);
        for (String plain : new String[] {
                "super-secret-password",
                "-----BEGIN OPENSSH PRIVATE KEY-----\nLINE1\nLINE2\n-----END OPENSSH PRIVATE KEY-----\n",
                "şifre-çğıöşü-🔐",
                ""
        }) {
            String encrypted = cipher.encrypt(plain, AAD);
            assertThat(SecretCipher.isEncrypted(encrypted)).isTrue();
            assertThat(cipher.isEncryptedWithCurrentKey(encrypted)).isTrue();
            assertThat(encrypted).startsWith("enc:v1:k1:");
            if (!plain.isEmpty()) {
                assertThat(encrypted).doesNotContain(plain);
            }
            assertThat(cipher.decrypt(encrypted, AAD)).isEqualTo(plain);
            assertThat(cipher.decryptIfEncrypted(encrypted, AAD)).isEqualTo(plain);
        }
    }

    @Test
    void eachEncryptionUsesAFreshNonce() {
        SecretCipher cipher = new SecretCipher("k1", KEY_1);
        String first = cipher.encrypt("same-secret", AAD);
        String second = cipher.encrypt("same-secret", AAD);

        assertThat(first).isNotEqualTo(second);
        assertThat(cipher.decrypt(first, AAD)).isEqualTo("same-secret");
        assertThat(cipher.decrypt(second, AAD)).isEqualTo("same-secret");
    }

    @Test
    void wrongAadFailsWithoutLeakingPlainOrCipherText() {
        SecretCipher cipher = new SecretCipher("k1", KEY_1);
        String plaintext = "top-secret-ssh-pass";
        String encrypted = cipher.encrypt(plaintext, SecretAad.logSource(1L, "password"));

        assertThatThrownBy(() -> cipher.decrypt(encrypted, SecretAad.logSource(2L, "password")))
                .isInstanceOf(SecretDecryptionException.class)
                .satisfies(ex -> {
                    assertThat(ex.getMessage()).doesNotContain(plaintext).doesNotContain(encrypted);
                    assertThat(ex.getCause()).isNull();
                });

        assertThatThrownBy(() -> cipher.decrypt(encrypted, SecretAad.logSource(1L, "passphrase")))
                .isInstanceOf(SecretDecryptionException.class);
    }

    @Test
    void wrongKeyFailsWithoutLeakingPlainOrCipherText() {
        SecretCipher writer = new SecretCipher("k1", KEY_1);
        SecretCipher wrongKeySameId = new SecretCipher("k1", KEY_2);
        SecretCipher unknownId = new SecretCipher("k2", KEY_2);

        String plaintext = "webhook-secret-token";
        String aad = SecretAad.notificationSettings(7L, "slack_webhook");
        String encrypted = writer.encrypt(plaintext, aad);

        assertThatThrownBy(() -> wrongKeySameId.decrypt(encrypted, aad))
                .isInstanceOf(SecretDecryptionException.class)
                .satisfies(ex -> assertThat(ex.getMessage()).doesNotContain(plaintext).doesNotContain(encrypted));

        assertThatThrownBy(() -> unknownId.decrypt(encrypted, aad))
                .isInstanceOf(SecretDecryptionException.class)
                .hasMessageContaining("k1")
                .satisfies(ex -> assertThat(ex.getMessage()).doesNotContain(plaintext).doesNotContain(encrypted));
    }

    @Test
    void oldKeyDecryptsWhileNewEncryptionsUseCurrentKey() {
        SecretCipher oldCipher = new SecretCipher("k1", KEY_1);
        String oldEncrypted = oldCipher.encrypt("legacy-secret", AAD);

        SecretCipher rotated = new SecretCipher("k2", KEY_2, Map.of("k1", KEY_1));
        assertThat(rotated.isEncryptedWithCurrentKey(oldEncrypted)).isFalse();
        assertThat(rotated.decrypt(oldEncrypted, AAD)).isEqualTo("legacy-secret");

        String freshEncrypted = rotated.encrypt("legacy-secret", AAD);
        assertThat(freshEncrypted).startsWith("enc:v1:k2:");
        assertThat(rotated.isEncryptedWithCurrentKey(freshEncrypted)).isTrue();
        assertThat(rotated.decrypt(freshEncrypted, AAD)).isEqualTo("legacy-secret");
        assertThatThrownBy(() -> oldCipher.decrypt(freshEncrypted, AAD))
                .isInstanceOf(SecretDecryptionException.class);
    }

    @Test
    void tamperedTagCiphertextOrNonceFails() {
        SecretCipher cipher = new SecretCipher("k1", KEY_1);
        String encrypted = cipher.encrypt("sensitive-value", AAD);
        String prefix = "enc:v1:k1:";
        byte[] raw = Base64.getUrlDecoder().decode(encrypted.substring(prefix.length()));

        // Flip last byte (inside the 128-bit GCM authentication tag).
        byte[] badTag = raw.clone();
        badTag[badTag.length - 1] ^= 0x01;
        String tamperedTag = prefix + Base64.getUrlEncoder().withoutPadding().encodeToString(badTag);
        assertThatThrownBy(() -> cipher.decrypt(tamperedTag, AAD))
                .isInstanceOf(SecretDecryptionException.class);

        // Flip first byte (inside the 12-byte nonce).
        byte[] badNonce = raw.clone();
        badNonce[0] ^= 0x01;
        String tamperedNonce = prefix + Base64.getUrlEncoder().withoutPadding().encodeToString(badNonce);
        assertThatThrownBy(() -> cipher.decrypt(tamperedNonce, AAD))
                .isInstanceOf(SecretDecryptionException.class);

        // Flip middle byte (inside ciphertext).
        byte[] badCiphertext = raw.clone();
        badCiphertext[12] ^= 0x01;
        String tamperedCt = prefix + Base64.getUrlEncoder().withoutPadding().encodeToString(badCiphertext);
        assertThatThrownBy(() -> cipher.decrypt(tamperedCt, AAD))
                .isInstanceOf(SecretDecryptionException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "plain-secret",
            "enc:v2:k1:AAAA",
            "enc:v1:",
            "enc:v1::AAAA",
            "enc:v1:k1:",
            "enc:v1:k1:extra:colon",
            "enc:v1:bad id:AAAA",
            "enc:v1:k1:!!!not-base64!!!",
            "enc:v1:k1:AAAA" // truncated (< 12 nonce + 16 tag bytes)
    })
    void malformedEnvelopesFailCleanly(String malformed) {
        SecretCipher cipher = new SecretCipher("k1", KEY_1);
        assertThatThrownBy(() -> cipher.decrypt(malformed, AAD))
                .isInstanceOf(SecretDecryptionException.class)
                .satisfies(ex -> assertThat(ex.getMessage()).doesNotContain(malformed.length() > 6 ? malformed : "\u0000"));
    }

    @Test
    void decryptIfEncryptedPassesPlaintextThroughAndDecryptsEncryptedValues() {
        SecretCipher cipher = new SecretCipher("k1", KEY_1);
        assertThat(SecretCipher.isEncrypted(null)).isFalse();
        assertThat(SecretCipher.isEncrypted("plain")).isFalse();
        assertThat(cipher.decryptIfEncrypted(null, AAD)).isNull();
        assertThat(cipher.decryptIfEncrypted("plain", AAD)).isEqualTo("plain");

        String encrypted = cipher.encrypt("secret", AAD);
        assertThat(cipher.decryptIfEncrypted(encrypted, AAD)).isEqualTo("secret");
    }

    @Test
    void fromConfigRequiresValidKeyByDefaultAndAllowsDevFallbackOnlyWhenExplicitlyPermitted() {
        // Default/production (allowDevFallback = false): blank key refuses startup.
        assertThatThrownBy(() -> SecretCipher.fromConfig("", "k1", "", false))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("SECRETS_ENCRYPTION_KEY");

        // Default/production: fixed dev key as current key refuses startup.
        String devKeyB64 = Base64.getEncoder().encodeToString(SecretCipher.DEV_ONLY_INSECURE_KEY);
        assertThatThrownBy(() -> SecretCipher.fromConfig(devKeyB64, "k1", "", false))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("development fallback");

        // Default/production: fixed dev key in OLD_KEYS under any id other than 'dev' refuses startup.
        assertThatThrownBy(() -> SecretCipher.fromConfig(KEY_1_B64, "k1", "legacy:" + devKeyB64, false))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("development fallback")
                .hasMessageContaining("legacy");

        // Default/production: dev-key recovery path (OLD_KEYS=dev:<devKey>) is allowed and decrypts dev rows.
        SecretCipher devWriter = SecretCipher.fromConfig("", "k1", "", true);
        String devCiphertext = devWriter.encrypt("written-with-dev", AAD);
        assertThat(devCiphertext).startsWith("enc:v1:dev:");
        SecretCipher recovery = SecretCipher.fromConfig(KEY_1_B64, "k1", "dev:" + devKeyB64, false);
        assertThat(recovery.currentKeyId()).isEqualTo("k1");
        assertThat(recovery.decrypt(devCiphertext, AAD)).isEqualTo("written-with-dev");
        assertThat(recovery.encrypt("fresh", AAD)).startsWith("enc:v1:k1:");

        // Invalid base64 or wrong byte length fails in every profile (including dev/local/test).
        assertThatThrownBy(() -> SecretCipher.fromConfig("not-base64!!!", "k1", "", true))
                .isInstanceOf(IllegalStateException.class);
        String shortKey = Base64.getEncoder().encodeToString(new byte[31]);
        assertThatThrownBy(() -> SecretCipher.fromConfig(shortKey, "k1", "", true))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("32 bytes");

        // In dev/local/test (allowDevFallback = true), blank key uses the deterministic dev key.
        SecretCipher dev1 = SecretCipher.fromConfig("", "k1", "", true);
        SecretCipher dev2 = SecretCipher.fromConfig(null, "k1", "", true);
        assertThat(dev1.currentKeyId()).isEqualTo(SecretCipher.DEV_KEY_ID);
        String devEncrypted = dev1.encrypt("dev-secret", AAD);
        assertThat(devEncrypted).startsWith("enc:v1:dev:");
        assertThat(dev2.decrypt(devEncrypted, AAD)).isEqualTo("dev-secret");

        // Valid config with old keys.
        SecretCipher configured = SecretCipher.fromConfig(KEY_2_B64, "k2", "k1:" + KEY_1_B64, false);
        assertThat(configured.currentKeyId()).isEqualTo("k2");
        String withK1 = new SecretCipher("k1", KEY_1).encrypt("rotated-secret", AAD);
        assertThat(configured.decrypt(withK1, AAD)).isEqualTo("rotated-secret");

        // Duplicate or colliding old key id fails startup.
        assertThatThrownBy(() -> SecretCipher.fromConfig(KEY_2_B64, "k1", "k1:" + KEY_1_B64, false))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Duplicate");
        assertThatThrownBy(() -> SecretCipher.fromConfig(KEY_2_B64, "k2", "k1:" + KEY_1_B64 + ",k1:" + KEY_1_B64, false))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Duplicate");
        assertThatThrownBy(() -> SecretCipher.fromConfig(KEY_2_B64, "k2", "badentry", false))
                .isInstanceOf(IllegalStateException.class);
    }
}
