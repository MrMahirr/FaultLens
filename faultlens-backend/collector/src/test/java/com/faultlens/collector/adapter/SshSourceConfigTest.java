package com.faultlens.collector.adapter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.faultlens.common.exception.CollectorException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SshSourceConfigTest {
    private static final String FP = "SHA256:47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU";
    private static final String PEM =
            "-----BEGIN OPENSSH PRIVATE KEY-----\\nAAAA\\n-----END OPENSSH PRIVATE KEY-----";

    @Test
    void buildsSafeTailCommandInFileModeIncludingGlobs() {
        SshSourceConfig config = SshSourceConfig.parseForPersistence(
                "{\"host\":\"10.0.0.5\",\"port\":\"2222\",\"username\":\"deploy\","
                        + "\"privateKey\":\"" + PEM + "\",\"passphrase\":\"secret-pass\","
                        + "\"hostKeyFingerprint\":\"" + FP + "\","
                        + "\"mode\":\"file\",\"logFilePath\":\"/var/log/nginx/*.log\"}");

        assertThat(config.host()).isEqualTo("10.0.0.5");
        assertThat(config.port()).isEqualTo(2222);
        assertThat(config.mode()).isEqualTo(SshSourceConfig.Mode.FILE);
        assertThat(config.buildCommand()).isEqualTo("tail -F -n 0 -- /var/log/nginx/*.log");
        assertThat(config.toString())
                .doesNotContain("BEGIN OPENSSH PRIVATE KEY")
                .doesNotContain("secret-pass");
    }

    @Test
    void buildsSafeDockerLogsCommandInDockerMode() {
        SshSourceConfig config = SshSourceConfig.parseForPersistence(
                "{\"host\":\"10.0.0.5\",\"username\":\"deploy\",\"password\":\"pw\","
                        + "\"hostKeyFingerprint\":\"" + FP + "\","
                        + "\"mode\":\"docker\",\"containerId\":\"f5d04ee310af\"}");

        assertThat(config.mode()).isEqualTo(SshSourceConfig.Mode.DOCKER);
        assertThat(config.buildCommand())
                .isEqualTo("docker logs --follow --since 0s --timestamps f5d04ee310af 2>&1");
        assertThat(config.toString()).doesNotContain("pw");
    }

    @Test
    void legacyConfigWithoutModeDefaultsToFileModeWhenPathIsValid() {
        SshSourceConfig config = SshSourceConfig.parseForStreaming(
                "{\"host\":\"10.0.0.5:2200\",\"username\":\"ops\",\"password\":\"pw\","
                        + "\"hostKeyFingerprint\":\"" + FP + "\",\"logFilePath\":\"/var/log/app.log\"}");

        assertThat(config.host()).isEqualTo("10.0.0.5");
        assertThat(config.port()).isEqualTo(2200);
        assertThat(config.mode()).isEqualTo(SshSourceConfig.Mode.FILE);
        assertThat(config.buildCommand()).isEqualTo("tail -F -n 0 -- /var/log/app.log");
    }

    @Test
    void legacyConfigWithoutHostKeyFingerprintFailsStreamingWithClearReason() {
        assertThatThrownBy(() -> SshSourceConfig.parseForStreaming(
                "{\"host\":\"10.0.0.5\",\"username\":\"ops\",\"password\":\"pw\","
                        + "\"logFilePath\":\"/var/log/app.log\"}"))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", SshSourceConfig.CODE_HOST_KEY_REQUIRED)
                .hasMessage(SshSourceConfig.HOST_KEY_NOT_CONFIRMED_REASON);
    }

    @Test
    void legacyConfigWithoutPathHasNoSilentFallback() {
        assertThatThrownBy(() -> SshSourceConfig.parseForStreaming(
                "{\"host\":\"10.0.0.5\",\"username\":\"ops\",\"password\":\"pw\","
                        + "\"hostKeyFingerprint\":\"" + FP + "\"}"))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", SshSourceConfig.CODE_INVALID_CONFIG);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "var/log/syslog",
            "/var/log/app.log; rm -rf /",
            "/var/log/$(whoami).log",
            "/var/log/`id`.log",
            "/var/log/my app.log",
            "/var/log/../etc/passwd",
            "/var/log/a..b.log",
            "/var/log/",
            "/",
            "/var/log/app.log | cat /etc/passwd",
            "/var/log/app.log && id",
            "/var/log/'app'.log",
            "/var/log/\"app\".log",
            "/var/log/app.log\nid"
    })
    void rejectsUnsafeFilePathsAndShellInjection(String badPath) {
        assertThatThrownBy(() -> SshSourceConfig.validateFilePath(badPath))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", SshSourceConfig.CODE_INVALID_CONFIG);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "-f",
            "api; rm -rf /",
            "api$(id)",
            "api`id`",
            "api name",
            "../etc",
            ".hidden",
            "api|cat",
            "api&bg"
    })
    void rejectsUnsafeContainerIds(String badContainerId) {
        assertThatThrownBy(() -> SshSourceConfig.validateContainerId(badContainerId))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", SshSourceConfig.CODE_INVALID_CONFIG);
    }

    @Test
    void rejectsContainerIdLongerThan128Chars() {
        String tooLong = "a".repeat(129);
        assertThatThrownBy(() -> SshSourceConfig.validateContainerId(tooLong))
                .isInstanceOf(CollectorException.class);
        assertThat(SshSourceConfig.validateContainerId("a".repeat(128))).hasSize(128);
    }

    @Test
    void rejectsPrivateKeyPathAndFilePathInPrivateKey() {
        assertThatThrownBy(() -> SshSourceConfig.parseForTest(
                "{\"host\":\"10.0.0.5\",\"username\":\"ops\",\"privateKeyPath\":\"/root/.ssh/id_rsa\","
                        + "\"logFilePath\":\"/var/log/app.log\"}"))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", SshSourceConfig.CODE_PRIVATE_KEY_PATH_NOT_ALLOWED);

        assertThatThrownBy(() -> SshSourceConfig.parseForTest(
                "{\"host\":\"10.0.0.5\",\"username\":\"ops\",\"privateKey\":\"/root/.ssh/id_rsa\","
                        + "\"logFilePath\":\"/var/log/app.log\"}"))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", SshSourceConfig.CODE_INVALID_CONFIG);
    }

    @Test
    void parseForPersistenceRequiresHostKeyFingerprintWhileParseForTestAllowsProbing() {
        String json = "{\"host\":\"10.0.0.5\",\"username\":\"ops\",\"password\":\"pw\","
                + "\"logFilePath\":\"/var/log/app.log\"}";

        assertThatThrownBy(() -> SshSourceConfig.parseForPersistence(json))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", SshSourceConfig.CODE_HOST_KEY_REQUIRED);

        SshSourceConfig probe = SshSourceConfig.parseForTest(json);
        assertThat(probe.hasHostKeyFingerprint()).isFalse();
    }

    @Test
    void rejectsInvalidModeAndInvalidPorts() {
        assertThatThrownBy(() -> SshSourceConfig.parseForTest(
                "{\"host\":\"10.0.0.5\",\"username\":\"ops\",\"password\":\"pw\","
                        + "\"mode\":\"shell\",\"logFilePath\":\"/var/log/app.log\"}"))
                .isInstanceOf(CollectorException.class);

        assertThatThrownBy(() -> SshSourceConfig.parseForTest(
                "{\"host\":\"10.0.0.5\",\"port\":\"99999\",\"username\":\"ops\",\"password\":\"pw\","
                        + "\"logFilePath\":\"/var/log/app.log\"}"))
                .isInstanceOf(CollectorException.class);
    }

    @Test
    void stripsBracketsFromIpv6LiteralsWithOrWithoutPort() {
        SshSourceConfig bare = SshSourceConfig.parseForTest(
                "{\"host\":\"[::1]\",\"username\":\"ops\",\"password\":\"pw\",\"logFilePath\":\"/var/log/app.log\"}");
        assertThat(bare.host()).isEqualTo("::1");
        assertThat(bare.port()).isEqualTo(22);

        SshSourceConfig withSeparatePort = SshSourceConfig.parseForTest(
                "{\"host\":\"[::1]\",\"port\":\"2222\",\"username\":\"ops\",\"password\":\"pw\",\"logFilePath\":\"/var/log/app.log\"}");
        assertThat(withSeparatePort.host()).isEqualTo("::1");
        assertThat(withSeparatePort.port()).isEqualTo(2222);

        SshSourceConfig withInlinePort = SshSourceConfig.parseForTest(
                "{\"host\":\"[::1]:2222\",\"username\":\"ops\",\"password\":\"pw\",\"logFilePath\":\"/var/log/app.log\"}");
        assertThat(withInlinePort.host()).isEqualTo("::1");
        assertThat(withInlinePort.port()).isEqualTo(2222);

        assertThatThrownBy(() -> SshSourceConfig.parseForTest(
                "{\"host\":\"[::1]:2222\",\"port\":\"22\",\"username\":\"ops\",\"password\":\"pw\",\"logFilePath\":\"/var/log/app.log\"}"))
                .isInstanceOf(CollectorException.class);
    }
}
