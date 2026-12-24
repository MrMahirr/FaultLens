package com.faultlens.collector.mapper;

import static com.faultlens.collector.mapper.SourceConfigSecrets.CODE_CREDENTIALS_REQUIRED;
import static com.faultlens.collector.mapper.SourceConfigSecrets.MASK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.faultlens.collector.mapper.SourceConfigSecrets.ReencryptResult;
import com.faultlens.common.crypto.SecretAad;
import com.faultlens.common.crypto.SecretCipher;
import com.faultlens.common.crypto.SecretDecryptionException;
import com.faultlens.common.enums.LogSourceType;
import com.faultlens.common.exception.CollectorException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class SourceConfigSecretsTest {
    private static final String FP_A = "SHA256:47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU";
    private static final String FP_B = "SHA256:9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0";

    private final ObjectMapper json = new ObjectMapper();

    @Test
    void classifiesSecretKeys() {
        assertThat(SourceConfigSecrets.isSecretKey("password")).isTrue();
        assertThat(SourceConfigSecrets.isSecretKey("sshPassword")).isTrue();
        assertThat(SourceConfigSecrets.isSecretKey("key_passphrase")).isTrue();
        assertThat(SourceConfigSecrets.isSecretKey("apiKey")).isTrue();
        assertThat(SourceConfigSecrets.isSecretKey("bearer-token")).isTrue();
        assertThat(SourceConfigSecrets.isSecretKey("privateKey")).isTrue();

        assertThat(SourceConfigSecrets.isSecretKey("privateKeyPath")).isFalse();
        assertThat(SourceConfigSecrets.isSecretKey("kubeconfigPath")).isFalse();
        assertThat(SourceConfigSecrets.isSecretKey("tokenFile")).isFalse();
        assertThat(SourceConfigSecrets.isSecretKey("host")).isFalse();
        assertThat(SourceConfigSecrets.isSecretKey("username")).isFalse();
        assertThat(SourceConfigSecrets.isSecretKey("passphrase")).isTrue();
        assertThat(SourceConfigSecrets.isSecretKey("hostKeyFingerprint")).isFalse();
    }

    @Test
    void masksAndRestoresMultilinePrivateKeyAndPassphraseWhileKeepingFingerprintVisible() throws Exception {
        String stored = "{\"host\":\"93.184.216.34\",\"username\":\"deploy\","
                + "\"privateKey\":\"-----BEGIN OPENSSH PRIVATE KEY-----\\nLINE1\\nLINE2\\n-----END OPENSSH PRIVATE KEY-----\\n\","
                + "\"passphrase\":\"key-secret\","
                + "\"hostKeyFingerprint\":\"" + FP_A + "\"}";

        String maskedJson = SourceConfigSecrets.mask(stored);
        JsonNode masked = json.readTree(maskedJson);
        assertThat(masked.get("privateKey").asText()).isEqualTo(MASK);
        assertThat(masked.get("passphrase").asText()).isEqualTo(MASK);
        assertThat(masked.get("hostKeyFingerprint").asText()).isEqualTo(FP_A);

        String restored = SourceConfigSecrets.restoreMasked(
                LogSourceType.SSH, maskedJson, LogSourceType.SSH, stored);
        assertThat(json.readTree(restored)).isEqualTo(json.readTree(stored));
    }

    @Test
    void masksSecretsIncludingNestedOnes() throws Exception {
        JsonNode masked = json.readTree(SourceConfigSecrets.mask(
                "{\"host\":\"h\",\"password\":\"p\",\"auth\":{\"token\":\"t\",\"user\":\"u\"},\"apiKey\":\"\"}"));

        assertThat(masked.get("host").asText()).isEqualTo("h");
        assertThat(masked.get("password").asText()).isEqualTo(MASK);
        assertThat(masked.get("auth").get("token").asText()).isEqualTo(MASK);
        assertThat(masked.get("auth").get("user").asText()).isEqualTo("u");
        // empty values stay empty so the UI can tell "not set" from "set"
        assertThat(masked.get("apiKey").asText()).isEmpty();
    }

    @Test
    void hidesConfigThatIsNotAJsonObject() {
        assertThat(SourceConfigSecrets.mask("password=hunter2")).isEqualTo("{}");
        assertThat(SourceConfigSecrets.mask("[\"x\"]")).isEqualTo("{}");
        assertThat(SourceConfigSecrets.mask(null)).isNull();
    }

    @Test
    void restoresStoredSecretWhenTargetIsUnchangedIncludingCanonicalDefaultPortAndFingerprintPadding()
            throws Exception {
        String stored = "{\"host\":\"93.184.216.34\",\"username\":\"deploy\",\"password\":\"s3cret\","
                + "\"hostKeyFingerprint\":\"" + FP_A + "\",\"logFilePath\":\"/var/log/a.log\"}";
        String incoming = "{\"host\":\"93.184.216.34\",\"port\":\"22\",\"username\":\"deploy\","
                + "\"password\":\"" + MASK + "\",\"hostKeyFingerprint\":\"" + FP_A + "=\","
                + "\"logFilePath\":\"/var/log/b.log\"}";

        String restored = SourceConfigSecrets.restoreMasked(
                LogSourceType.SSH, incoming, LogSourceType.SSH, stored);

        JsonNode node = json.readTree(restored);
        assertThat(node.get("password").asText()).isEqualTo("s3cret");
        assertThat(node.get("logFilePath").asText()).isEqualTo("/var/log/b.log");
    }

    @Test
    void rejectsMaskedSecretWhenHostChanges() {
        String stored = "{\"host\":\"93.184.216.34\",\"port\":\"22\",\"username\":\"deploy\","
                + "\"password\":\"s3cret\",\"hostKeyFingerprint\":\"" + FP_A + "\"}";
        String incoming = "{\"host\":\"attacker.example\",\"port\":\"22\",\"username\":\"deploy\","
                + "\"password\":\"" + MASK + "\",\"hostKeyFingerprint\":\"" + FP_A + "\"}";

        assertThatThrownBy(() -> SourceConfigSecrets.restoreMasked(
                LogSourceType.SSH, incoming, LogSourceType.SSH, stored))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", CODE_CREDENTIALS_REQUIRED);
    }

    @Test
    void rejectsMaskedSecretWhenPortChanges() {
        String stored = "{\"host\":\"93.184.216.34\",\"port\":\"22\",\"username\":\"deploy\","
                + "\"password\":\"s3cret\",\"hostKeyFingerprint\":\"" + FP_A + "\"}";
        String incoming = "{\"host\":\"93.184.216.34\",\"port\":\"2222\",\"username\":\"deploy\","
                + "\"password\":\"" + MASK + "\",\"hostKeyFingerprint\":\"" + FP_A + "\"}";

        assertThatThrownBy(() -> SourceConfigSecrets.restoreMasked(
                LogSourceType.SSH, incoming, LogSourceType.SSH, stored))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", CODE_CREDENTIALS_REQUIRED);
    }

    @Test
    void rejectsMaskedSecretWhenUsernameChanges() {
        String stored = "{\"host\":\"93.184.216.34\",\"port\":\"22\",\"username\":\"deploy\","
                + "\"password\":\"s3cret\",\"hostKeyFingerprint\":\"" + FP_A + "\"}";
        String incoming = "{\"host\":\"93.184.216.34\",\"port\":\"22\",\"username\":\"root\","
                + "\"password\":\"" + MASK + "\",\"hostKeyFingerprint\":\"" + FP_A + "\"}";

        assertThatThrownBy(() -> SourceConfigSecrets.restoreMasked(
                LogSourceType.SSH, incoming, LogSourceType.SSH, stored))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", CODE_CREDENTIALS_REQUIRED);
    }

    @Test
    void rejectsMaskedSecretWhenHostKeyFingerprintChanges() {
        String stored = "{\"host\":\"93.184.216.34\",\"port\":\"22\",\"username\":\"deploy\","
                + "\"password\":\"s3cret\",\"hostKeyFingerprint\":\"" + FP_A + "\"}";
        String incoming = "{\"host\":\"93.184.216.34\",\"port\":\"22\",\"username\":\"deploy\","
                + "\"password\":\"" + MASK + "\",\"hostKeyFingerprint\":\"" + FP_B + "\"}";

        assertThatThrownBy(() -> SourceConfigSecrets.restoreMasked(
                LogSourceType.SSH, incoming, LogSourceType.SSH, stored))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", CODE_CREDENTIALS_REQUIRED);
    }

    @Test
    void rejectsMaskedSecretWhenSourceTypeChanges() {
        String stored = "{\"host\":\"93.184.216.34\",\"port\":\"22\",\"username\":\"deploy\",\"password\":\"s3cret\"}";
        String incoming = "{\"host\":\"93.184.216.34\",\"port\":\"22\",\"username\":\"deploy\",\"password\":\"" + MASK + "\"}";

        assertThatThrownBy(() -> SourceConfigSecrets.restoreMasked(
                LogSourceType.DOCKER, incoming, LogSourceType.SSH, stored))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", CODE_CREDENTIALS_REQUIRED);
    }

    @Test
    void dropsMaskWithoutStoredCounterpartInsteadOfSavingItAsPassword() throws Exception {
        JsonNode node = json.readTree(SourceConfigSecrets.restoreMasked(
                "{\"host\":\"h\",\"password\":\"" + MASK + "\"}", "{\"host\":\"h\"}"));

        assertThat(node.has("password")).isFalse();
    }

    @Test
    void leavesConfigWithoutMaskUntouchedEvenWhenTargetChanges() {
        String incoming = "{\"host\":\"new-host\",\"password\":\"brand-new\"}";
        assertThat(SourceConfigSecrets.restoreMasked(
                LogSourceType.SSH, incoming, LogSourceType.SSH, "{\"host\":\"old-host\",\"password\":\"old\"}"))
                .isSameAs(incoming);
    }

    @Test
    void maskThenRestoreRoundTripsTheOriginal() throws Exception {
        String stored = "{\"host\":\"h\",\"username\":\"u\",\"password\":\"p@ss\",\"privateKeyPath\":\"/k\"}";

        String roundTrip = SourceConfigSecrets.restoreMasked(SourceConfigSecrets.mask(stored), stored);

        assertThat(json.readTree(roundTrip)).isEqualTo(json.readTree(stored));
    }

    @Test
    void encryptsOnlySecretKeysAndBindsEachFieldToProjectAad() throws Exception {
        byte[] key1 = "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8);
        byte[] key2 = "fedcba9876543210fedcba9876543210".getBytes(StandardCharsets.UTF_8);
        SecretCipher cipher = new SecretCipher("k1", key1);

        String plain = "{\"host\":\"93.184.216.34\",\"port\":\"22\",\"username\":\"deploy\","
                + "\"password\":\"ssh-pass\",\"passphrase\":\"key-pass\","
                + "\"privateKey\":\"-----BEGIN OPENSSH PRIVATE KEY-----\\nBODY\\n-----END OPENSSH PRIVATE KEY-----\\n\","
                + "\"privateKeyPath\":\"/not/secret\",\"hostKeyFingerprint\":\"" + FP_A + "\","
                + "\"auth\":{\"token\":\"nested-tok\",\"user\":\"alice\"},\"apiKey\":\"\"}";

        String encryptedJson = SourceConfigSecrets.encryptSecrets(plain, 10L, cipher);
        JsonNode enc = json.readTree(encryptedJson);

        // Non-secret fields and empty secrets remain readable.
        assertThat(enc.get("host").asText()).isEqualTo("93.184.216.34");
        assertThat(enc.get("port").asText()).isEqualTo("22");
        assertThat(enc.get("username").asText()).isEqualTo("deploy");
        assertThat(enc.get("privateKeyPath").asText()).isEqualTo("/not/secret");
        assertThat(enc.get("hostKeyFingerprint").asText()).isEqualTo(FP_A);
        assertThat(enc.get("auth").get("user").asText()).isEqualTo("alice");
        assertThat(enc.get("apiKey").asText()).isEmpty();

        // Secret fields are encrypted and do not contain plain text.
        assertThat(enc.get("password").asText()).startsWith("enc:v1:k1:").doesNotContain("ssh-pass");
        assertThat(enc.get("passphrase").asText()).startsWith("enc:v1:k1:").doesNotContain("key-pass");
        assertThat(enc.get("privateKey").asText()).startsWith("enc:v1:k1:").doesNotContain("BEGIN OPENSSH");
        assertThat(enc.get("auth").get("token").asText()).startsWith("enc:v1:k1:").doesNotContain("nested-tok");

        // Decrypts cleanly in the owning project.
        String decryptedJson = SourceConfigSecrets.decryptSecrets(encryptedJson, 10L, cipher);
        assertThat(json.readTree(decryptedJson)).isEqualTo(json.readTree(plain));

        // Fails to decrypt when copied to another project.
        assertThatThrownBy(() -> SourceConfigSecrets.decryptSecrets(encryptedJson, 99L, cipher))
                .isInstanceOf(SecretDecryptionException.class);

        // Re-encryption is a no-op when already on the current key.
        assertThat(SourceConfigSecrets.reencryptSecrets(encryptedJson, 10L, cipher)).isEmpty();

        // Re-encrypts plain text and rotated-key rows to the new current key.
        SecretCipher rotated = new SecretCipher("k2", key2, Map.of("k1", key1));
        Optional<String> reencrypted = SourceConfigSecrets.reencryptSecrets(encryptedJson, 10L, rotated);
        assertThat(reencrypted).isPresent();
        JsonNode rotatedNode = json.readTree(reencrypted.get());
        assertThat(rotatedNode.get("password").asText()).startsWith("enc:v1:k2:");
        assertThat(rotatedNode.get("auth").get("token").asText()).startsWith("enc:v1:k2:");
        assertThat(json.readTree(SourceConfigSecrets.decryptSecrets(reencrypted.get(), 10L, rotated)))
                .isEqualTo(json.readTree(plain));
        assertThat(SourceConfigSecrets.reencryptSecrets(reencrypted.get(), 10L, rotated)).isEmpty();
    }

    @Test
    void walkersHandleArraysNestedSecretsInArraysAndEncryptLegacyNonTextScalarsAsJsonText() throws Exception {
        byte[] key1 = "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8);
        byte[] key2 = "fedcba9876543210fedcba9876543210".getBytes(StandardCharsets.UTF_8);
        SecretCipher cipher1 = new SecretCipher("k1", key1);
        SecretCipher cipher2 = new SecretCipher("k2", key2, Map.of("k1", key1));

        // "!" and "." never occur in base64url, so doesNotContain cannot hit ciphertext by chance.
        String plain = "{\"host\":\"93.184.216.34\",\"port\":22,\"username\":\"deploy\","
                + "\"hosts\":[{\"host\":\"a\",\"password\":\"p1!\"},{\"host\":\"b\",\"password\":\"p2!\"}],"
                + "\"tokens\":[\"tok1\",\"\",42.5,true,null],"
                + "\"password\":12345,\"secret\":true,\"apiKey\":null,"
                + "\"tags\":[\"prod\",\"eu\"]}";

        // Mask handles arrays, nested objects in arrays, and masks non-text secret values without throwing.
        JsonNode masked = json.readTree(SourceConfigSecrets.mask(plain));
        assertThat(masked.get("hosts").get(0).get("host").asText()).isEqualTo("a");
        assertThat(masked.get("hosts").get(0).get("password").asText()).isEqualTo(MASK);
        assertThat(masked.get("hosts").get(1).get("password").asText()).isEqualTo(MASK);
        assertThat(masked.get("tokens").get(0).asText()).isEqualTo(MASK);
        assertThat(masked.get("tokens").get(1).asText()).isEmpty();
        assertThat(masked.get("tokens").get(2).asText()).isEqualTo(MASK);
        assertThat(masked.get("tokens").get(3).asText()).isEqualTo(MASK);
        assertThat(masked.get("tokens").get(4).isNull()).isTrue();
        assertThat(masked.get("password").asText()).isEqualTo(MASK);
        assertThat(masked.get("secret").asText()).isEqualTo(MASK);
        assertThat(masked.get("apiKey").isNull()).isTrue();
        assertThat(masked.get("tags").get(0).asText()).isEqualTo("prod");

        // encryptSecrets encrypts textual secrets AND legacy non-text non-null scalars as JSON text
        // with bracketed AAD paths, while keeping null and non-secret types intact.
        String encryptedJson = SourceConfigSecrets.encryptSecrets(plain, 10L, cipher1);
        JsonNode enc = json.readTree(encryptedJson);
        String encHost0 = enc.get("hosts").get(0).get("password").asText();
        String encHost1 = enc.get("hosts").get(1).get("password").asText();
        String encTok0 = enc.get("tokens").get(0).asText();
        String encTok2 = enc.get("tokens").get(2).asText();
        String encTok3 = enc.get("tokens").get(3).asText();
        String encPw = enc.get("password").asText();
        String encSecret = enc.get("secret").asText();

        assertThat(encHost0).startsWith("enc:v1:k1:").doesNotContain("p1!");
        assertThat(encHost1).startsWith("enc:v1:k1:").doesNotContain("p2!");
        assertThat(encTok0).startsWith("enc:v1:k1:").doesNotContain("tok1");
        assertThat(encTok2).startsWith("enc:v1:k1:").doesNotContain("42.5");
        assertThat(encTok3).startsWith("enc:v1:k1:").doesNotContain("true");
        assertThat(encPw).startsWith("enc:v1:k1:").doesNotContain("12345");
        assertThat(encSecret).startsWith("enc:v1:k1:").doesNotContain("true");

        // Verify exact AAD binding for array element paths (swapping indices must fail).
        assertThat(cipher1.decrypt(encHost0, SecretAad.logSource(10L, "hosts[0].password"))).isEqualTo("p1!");
        assertThat(cipher1.decrypt(encHost1, SecretAad.logSource(10L, "hosts[1].password"))).isEqualTo("p2!");
        assertThat(cipher1.decrypt(encTok0, SecretAad.logSource(10L, "tokens[0]"))).isEqualTo("tok1");
        assertThat(cipher1.decrypt(encTok2, SecretAad.logSource(10L, "tokens[2]"))).isEqualTo("42.5");
        assertThat(cipher1.decrypt(encTok3, SecretAad.logSource(10L, "tokens[3]"))).isEqualTo("true");
        assertThat(cipher1.decrypt(encPw, SecretAad.logSource(10L, "password"))).isEqualTo("12345");
        assertThat(cipher1.decrypt(encSecret, SecretAad.logSource(10L, "secret"))).isEqualTo("true");
        assertThatThrownBy(() -> cipher1.decrypt(encHost0, SecretAad.logSource(10L, "hosts[1].password")))
                .isInstanceOf(SecretDecryptionException.class);

        // Non-secret fields, empty strings, and null stay unchanged with their original JSON types.
        assertThat(enc.get("port").isNumber()).isTrue();
        assertThat(enc.get("port").asInt()).isEqualTo(22);
        assertThat(enc.get("apiKey").isNull()).isTrue();
        assertThat(enc.get("tokens").get(1).asText()).isEmpty();
        assertThat(enc.get("tokens").get(4).isNull()).isTrue();
        assertThat(enc.get("tags").get(0).asText()).isEqualTo("prod");

        // decryptSecrets returns the encrypted legacy scalars as strings while preserving non-secret types and null.
        JsonNode decrypted = json.readTree(SourceConfigSecrets.decryptSecrets(encryptedJson, 10L, cipher1));
        assertThat(decrypted.get("port").isNumber()).isTrue();
        assertThat(decrypted.get("hosts").get(0).get("password").asText()).isEqualTo("p1!");
        assertThat(decrypted.get("tokens").get(0).asText()).isEqualTo("tok1");
        assertThat(decrypted.get("tokens").get(2).asText()).isEqualTo("42.5");
        assertThat(decrypted.get("tokens").get(3).asText()).isEqualTo("true");
        assertThat(decrypted.get("tokens").get(4).isNull()).isTrue();
        assertThat(decrypted.get("password").asText()).isEqualTo("12345");
        assertThat(decrypted.get("secret").asText()).isEqualTo("true");
        assertThat(decrypted.get("apiKey").isNull()).isTrue();

        // reencryptSecrets encrypts legacy plain non-text scalars directly AND rotates encrypted ones to k2.
        Optional<String> fromPlain = SourceConfigSecrets.reencryptSecrets(plain, 10L, cipher1);
        assertThat(fromPlain).isPresent();
        JsonNode fromPlainNode = json.readTree(fromPlain.get());
        assertThat(fromPlainNode.get("password").asText()).startsWith("enc:v1:k1:");
        assertThat(fromPlainNode.get("secret").asText()).startsWith("enc:v1:k1:");
        assertThat(fromPlainNode.get("tokens").get(2).asText()).startsWith("enc:v1:k1:");
        assertThat(fromPlainNode.get("tokens").get(3).asText()).startsWith("enc:v1:k1:");

        Optional<String> rotated = SourceConfigSecrets.reencryptSecrets(encryptedJson, 10L, cipher2);
        assertThat(rotated).isPresent();
        JsonNode rotatedNode = json.readTree(rotated.get());
        assertThat(rotatedNode.get("hosts").get(0).get("password").asText()).startsWith("enc:v1:k2:");
        assertThat(rotatedNode.get("hosts").get(1).get("password").asText()).startsWith("enc:v1:k2:");
        assertThat(rotatedNode.get("tokens").get(0).asText()).startsWith("enc:v1:k2:");
        assertThat(rotatedNode.get("tokens").get(2).asText()).startsWith("enc:v1:k2:");
        assertThat(rotatedNode.get("password").asText()).startsWith("enc:v1:k2:");
        assertThat(rotatedNode.get("secret").asText()).startsWith("enc:v1:k2:");
        assertThat(json.readTree(SourceConfigSecrets.decryptSecrets(rotated.get(), 10L, cipher2)))
                .isEqualTo(decrypted);
    }

    @Test
    void validateSecretValuesRejectsNonTextNonNullScalarsInObjectsAndArrays() {
        // String, empty string, null secrets, and non-secret numbers/booleans are accepted.
        SourceConfigSecrets.validateSecretValues(
                "{\"host\":\"h\",\"port\":22,\"tls\":true,\"password\":\"p\",\"apiKey\":\"\","
                        + "\"passphrase\":null,\"auth\":{\"token\":\"t\",\"retries\":3},"
                        + "\"hosts\":[{\"host\":\"a\",\"password\":\"p1\",\"port\":22}],"
                        + "\"tokens\":[\"t1\",null],\"tags\":[1,true]}");
        SourceConfigSecrets.validateSecretValues(null);
        SourceConfigSecrets.validateSecretValues("");
        SourceConfigSecrets.validateSecretValues("{}");

        for (String invalid : new String[] {
                "{\"password\":12345}",
                "{\"secret\":true}",
                "{\"auth\":{\"token\":42}}",
                "{\"auth\":{\"apiKey\":false}}",
                "{\"hosts\":[{\"host\":\"a\",\"password\":999}]}",
                "{\"tokens\":[\"ok\",42]}",
                "{\"tokens\":[true]}"
        }) {
            assertThatThrownBy(() -> SourceConfigSecrets.validateSecretValues(invalid))
                    .as("config %s", invalid)
                    .isInstanceOf(CollectorException.class)
                    .hasFieldOrPropertyWithValue("errorCode", SourceConfigSecrets.CODE_INVALID_SOURCE_CONFIG);
        }
    }

    @Test
    void restoreMaskedRefusesMasksInsideArraysOrNestedObjectsWhileRestoringTopLevelMasks() throws Exception {
        String storedHosts = "{\"hosts\":[{\"host\":\"a\",\"password\":\"pa\"}]}";
        String retargetedArray = "{\"hosts\":[{\"host\":\"evil\",\"password\":\"" + MASK + "\"}]}";
        assertThat(SourceConfigSecrets.containsMask(retargetedArray)).isTrue();
        assertThatThrownBy(() -> SourceConfigSecrets.restoreMasked(retargetedArray, storedHosts))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", CODE_CREDENTIALS_REQUIRED)
                .hasMessageContaining("re-enter");

        // Even when array target looks unchanged, nested/array masks are refused.
        String unchangedArray = "{\"hosts\":[{\"host\":\"a\",\"password\":\"" + MASK + "\"}]}";
        assertThatThrownBy(() -> SourceConfigSecrets.restoreMasked(unchangedArray, storedHosts))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", CODE_CREDENTIALS_REQUIRED)
                .hasMessageContaining("re-enter");

        // Scalar secret array mask is refused.
        String storedTokens = "{\"tokens\":[\"tok1\"]}";
        String maskedTokens = "{\"tokens\":[\"" + MASK + "\"]}";
        assertThatThrownBy(() -> SourceConfigSecrets.restoreMasked(maskedTokens, storedTokens))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", CODE_CREDENTIALS_REQUIRED)
                .hasMessageContaining("re-enter");

        // Nested object mask is refused.
        String storedNested = "{\"host\":\"a\",\"auth\":{\"token\":\"t1\"}}";
        String maskedNested = "{\"host\":\"a\",\"auth\":{\"token\":\"" + MASK + "\"}}";
        assertThatThrownBy(() -> SourceConfigSecrets.restoreMasked(maskedNested, storedNested))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", CODE_CREDENTIALS_REQUIRED)
                .hasMessageContaining("re-enter");

        // Top-level mask is still restored when nested/array secrets are re-entered directly.
        String storedTopAndNested = "{\"host\":\"a\",\"password\":\"top-pw\",\"auth\":{\"token\":\"old-tok\"}}";
        String incomingTopMaskOnly = "{\"host\":\"a\",\"password\":\"" + MASK + "\",\"auth\":{\"token\":\"new-tok\"}}";
        JsonNode restored = json.readTree(SourceConfigSecrets.restoreMasked(incomingTopMaskOnly, storedTopAndNested));
        assertThat(restored.get("password").asText()).isEqualTo("top-pw");
        assertThat(restored.get("auth").get("token").asText()).isEqualTo("new-tok");
    }

    @Test
    void reencryptionHandlesEachFieldIndependentlyAndEncryptUnencryptedLeavesExistingCiphertextUntouched()
            throws Exception {
        byte[] key1 = "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8);
        byte[] key2 = "fedcba9876543210fedcba9876543210".getBytes(StandardCharsets.UTF_8);
        SecretCipher cipher1 = new SecretCipher("k1", key1);
        SecretCipher cipher2 = new SecretCipher("k2", key2, Map.of("k1", key1));

        String brokenCiphertext = "enc:v1:missing:AAAAAAAAAAAAAAAAAAAAAA";
        String oldKeyToken = cipher1.encrypt("old-tok", SecretAad.logSource(10L, "auth.token"));
        String mixed = "{\"host\":\"h\",\"password\":\"" + brokenCiphertext + "\","
                + "\"passphrase\":\"plain-passphrase\",\"auth\":{\"token\":\"" + oldKeyToken + "\"}}";

        // Per-field re-encryption encrypts plain-text and old-key fields while leaving unreadable ciphertext untouched.
        ReencryptResult result = SourceConfigSecrets.reencryptSecretsWithReport(mixed, 10L, cipher2);
        assertThat(result.hasUnreadableFields()).isTrue();
        assertThat(result.unreadableFields()).isEqualTo(1);
        assertThat(result.updatedConfig()).isPresent();

        JsonNode updated = json.readTree(result.updatedConfig().get());
        assertThat(updated.get("password").asText()).isEqualTo(brokenCiphertext);
        assertThat(updated.get("passphrase").asText()).startsWith("enc:v1:k2:").doesNotContain("plain-passphrase");
        assertThat(cipher2.decrypt(updated.get("passphrase").asText(), SecretAad.logSource(10L, "passphrase")))
                .isEqualTo("plain-passphrase");
        assertThat(updated.get("auth").get("token").asText()).startsWith("enc:v1:k2:");
        assertThat(cipher2.decrypt(updated.get("auth").get("token").asText(), SecretAad.logSource(10L, "auth.token")))
                .isEqualTo("old-tok");

        // encryptUnencryptedSecrets leaves existing enc:v1: values untouched and encrypts plain-text ones.
        String partiallyEncrypted = SourceConfigSecrets.encryptUnencryptedSecrets(mixed, 10L, cipher2);
        JsonNode partialNode = json.readTree(partiallyEncrypted);
        assertThat(partialNode.get("password").asText()).isEqualTo(brokenCiphertext);
        assertThat(partialNode.get("auth").get("token").asText()).isEqualTo(oldKeyToken);
        assertThat(partialNode.get("passphrase").asText()).startsWith("enc:v1:k2:");

        // When every secret already starts with enc:v1:, encryptUnencryptedSecrets returns the original string as-is.
        String allEncrypted = "{\"host\":\"h\",\"password\":\"" + brokenCiphertext + "\"}";
        assertThat(SourceConfigSecrets.encryptUnencryptedSecrets(allEncrypted, 10L, cipher2)).isSameAs(allEncrypted);

        // Literal enc:v1: plaintext encrypted via encryptSecrets round-trips back to the literal string.
        String literal = "{\"host\":\"h\",\"password\":\"enc:v1:literal-user-secret\"}";
        String stored = SourceConfigSecrets.encryptSecrets(literal, 10L, cipher1);
        assertThat(json.readTree(stored).get("password").asText())
                .startsWith("enc:v1:k1:")
                .isNotEqualTo("enc:v1:literal-user-secret");
        assertThat(json.readTree(SourceConfigSecrets.decryptSecrets(stored, 10L, cipher1)).get("password").asText())
                .isEqualTo("enc:v1:literal-user-secret");
    }
}
