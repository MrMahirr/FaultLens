package com.faultlens.collector.mapper;

import static com.faultlens.collector.mapper.SourceConfigSecrets.CODE_CREDENTIALS_REQUIRED;
import static com.faultlens.collector.mapper.SourceConfigSecrets.MASK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.faultlens.common.enums.LogSourceType;
import com.faultlens.common.exception.CollectorException;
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
}
