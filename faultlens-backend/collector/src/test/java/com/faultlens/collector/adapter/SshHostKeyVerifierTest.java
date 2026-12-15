package com.faultlens.collector.adapter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jcraft.jsch.HostKeyRepository;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class SshHostKeyVerifierTest {
    private static byte[] sshKeyBlob(String algorithm, byte[] body) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        DataOutputStream data = new DataOutputStream(out);
        byte[] algoBytes = algorithm.getBytes(StandardCharsets.US_ASCII);
        data.writeInt(algoBytes.length);
        data.write(algoBytes);
        data.writeInt(body.length);
        data.write(body);
        return out.toByteArray();
    }

    @Test
    void acceptsMatchingHostKeyAndExtractsType() throws Exception {
        byte[] key = sshKeyBlob("ssh-ed25519", new byte[] {1, 2, 3, 4, 5, 6, 7, 8});
        String expected = SshHostKeyVerifier.computeSha256Fingerprint(key);

        SshHostKeyVerifier verifier = SshHostKeyVerifier.verify(expected);
        int result = verifier.check("10.0.0.5", key);

        assertThat(result).isEqualTo(HostKeyRepository.OK);
        assertThat(verifier.isMatched()).isTrue();
        assertThat(verifier.isMismatch()).isFalse();
        assertThat(verifier.observedFingerprint()).isEqualTo(expected);
        assertThat(verifier.observedKeyType()).isEqualTo("ssh-ed25519");
    }

    @Test
    void rejectsMismatchedHostKeyWithChangedAndRecordsObservedKey() throws Exception {
        byte[] expectedKey = sshKeyBlob("ssh-ed25519", new byte[] {1, 2, 3, 4});
        byte[] actualKey = sshKeyBlob("ssh-rsa", new byte[] {9, 8, 7, 6});
        String expectedFp = SshHostKeyVerifier.computeSha256Fingerprint(expectedKey);
        String actualFp = SshHostKeyVerifier.computeSha256Fingerprint(actualKey);

        SshHostKeyVerifier verifier = SshHostKeyVerifier.verify(expectedFp);
        int result = verifier.check("10.0.0.5", actualKey);

        assertThat(result).isEqualTo(HostKeyRepository.CHANGED);
        assertThat(verifier.isMatched()).isFalse();
        assertThat(verifier.isMismatch()).isTrue();
        assertThat(verifier.observedFingerprint()).isEqualTo(actualFp);
        assertThat(verifier.observedKeyType()).isEqualTo("ssh-rsa");
    }

    @Test
    void probeModeAlwaysReturnsNotIncludedWhileCapturingFingerprintAndType() throws Exception {
        byte[] key = sshKeyBlob("ecdsa-sha2-nistp256", new byte[] {4, 5, 6, 7});
        String expectedFp = SshHostKeyVerifier.computeSha256Fingerprint(key);

        SshHostKeyVerifier verifier = SshHostKeyVerifier.probe();
        int result = verifier.check("10.0.0.5", key);

        assertThat(result).isEqualTo(HostKeyRepository.NOT_INCLUDED);
        assertThat(verifier.isMatched()).isFalse();
        assertThat(verifier.isMismatch()).isFalse();
        assertThat(verifier.observedFingerprint()).isEqualTo(expectedFp);
        assertThat(verifier.observedKeyType()).isEqualTo("ecdsa-sha2-nistp256");
    }

    @Test
    void handlesMissingKeyBytesAndNormalizesOptionalPadding() throws Exception {
        byte[] key = sshKeyBlob("ssh-ed25519", new byte[] {42, 43});
        String fp = SshHostKeyVerifier.computeSha256Fingerprint(key);
        assertThat(fp).startsWith("SHA256:").doesNotEndWith("=");

        // Optional '=' padding is accepted and normalized
        SshHostKeyVerifier verifier = SshHostKeyVerifier.verify(fp + "=");
        assertThat(verifier.check("h", key)).isEqualTo(HostKeyRepository.OK);
        assertThat(verifier.check("h", null)).isEqualTo(HostKeyRepository.NOT_INCLUDED);
        assertThat(verifier.check("h", new byte[0])).isEqualTo(HostKeyRepository.NOT_INCLUDED);

        assertThatThrownBy(() -> SshHostKeyVerifier.verify("MD5:aa:bb:cc"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
