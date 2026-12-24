package com.faultlens.api.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.faultlens.api.notification.WebhookHttpClient;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;
import org.apache.hc.client5.http.DnsResolver;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class SlackNotificationServiceTest {

    @Test
    void rejectsBlankAndNonSlackUrls() {
        SlackNotificationService service = new SlackNotificationService(new ObjectMapper());
        try {
            assertThat(service.sendNotification(null, "hi")).isFalse();
            assertThat(service.sendNotification("   ", "hi")).isFalse();
            assertThat(service.sendNotification("https://evil.example/services/a/b/c", "hi")).isFalse();
        } finally {
            service.destroy();
        }
    }

    @Test
    void slackSenderEndsPromptlyWhenServerStallsAfterHeaders() throws Exception {
        SSLContext ssl = selfSignedContext("hooks.slack.com");
        CountDownLatch releaseServer = new CountDownLatch(1);
        ExecutorService serverPool = Executors.newSingleThreadExecutor();
        try (SSLServerSocket server = (SSLServerSocket) ssl.getServerSocketFactory()
                .createServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
            int port = server.getLocalPort();
            serverPool.submit(() -> {
                try (SSLSocket socket = (SSLSocket) server.accept()) {
                    BufferedReader reader = new BufferedReader(
                            new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
                    String line;
                    while ((line = reader.readLine()) != null && !line.isEmpty()) {
                        // drain request headers
                    }
                    OutputStream out = socket.getOutputStream();
                    out.write("HTTP/1.1 200 OK\r\nContent-Length: 10000000\r\n\r\n"
                            .getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                    releaseServer.await(5, TimeUnit.SECONDS);
                } catch (Exception ignored) {
                }
            });

            DnsResolver loopback = new DnsResolver() {
                @Override
                public InetAddress[] resolve(String host) throws java.net.UnknownHostException {
                    return new InetAddress[] {InetAddress.getByName("127.0.0.1")};
                }

                @Override
                public String resolveCanonicalHostname(String host) {
                    return host;
                }
            };
            WebhookHttpClient client = new WebhookHttpClient(
                    true, loopback, ssl, Duration.ofSeconds(2), Duration.ofSeconds(3));
            SlackNotificationService service = new SlackNotificationService(
                    new ObjectMapper(), client, url -> url.startsWith("https://hooks.slack.com:"));
            try {
                long started = System.nanoTime();
                boolean ok = service.sendNotification("https://hooks.slack.com:" + port + "/services/T/B/X", "hello");
                long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

                assertThat(ok).isTrue();
                assertThat(elapsedMs).isLessThan(1500L);
            } finally {
                service.destroy();
            }
        } finally {
            releaseServer.countDown();
            serverPool.shutdownNow();
        }
    }

    private static SSLContext selfSignedContext(String dnsName) throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("EC");
        gen.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = gen.generateKeyPair();

        byte[] ecdsaSha256 = derTag(0x30, derTag(0x06,
                new byte[] {0x2a, (byte) 0x86, 0x48, (byte) 0xce, 0x3d, 0x04, 0x03, 0x02}));
        byte[] name = derTag(0x30, derTag(0x31, derTag(0x30, concat(
                derTag(0x06, new byte[] {0x55, 0x04, 0x03}),
                derTag(0x0c, dnsName.getBytes(StandardCharsets.UTF_8))))));
        byte[] validity = derTag(0x30, concat(
                derTag(0x17, "250101000000Z".getBytes(StandardCharsets.US_ASCII)),
                derTag(0x17, "350101000000Z".getBytes(StandardCharsets.US_ASCII))));
        byte[] sanExt = derTag(0x30, concat(
                derTag(0x06, new byte[] {0x55, 0x1d, 0x11}),
                derTag(0x04, derTag(0x30, derTag(0x82, dnsName.getBytes(StandardCharsets.US_ASCII))))));
        byte[] tbs = derTag(0x30, concat(
                derTag(0xa0, derTag(0x02, BigInteger.valueOf(2).toByteArray())),
                derTag(0x02, BigInteger.valueOf((System.nanoTime() & 0x7fff_ffffL) | 1L).toByteArray()),
                ecdsaSha256, name, validity, name, kp.getPublic().getEncoded(),
                derTag(0xa3, derTag(0x30, sanExt))));

        Signature sig = Signature.getInstance("SHA256withECDSA");
        sig.initSign(kp.getPrivate());
        sig.update(tbs);
        byte[] sigBytes = sig.sign();
        byte[] bitString = new byte[sigBytes.length + 1];
        System.arraycopy(sigBytes, 0, bitString, 1, sigBytes.length);

        byte[] certDer = derTag(0x30, concat(tbs, ecdsaSha256, derTag(0x03, bitString)));
        X509Certificate cert = (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(certDer));

        char[] password = "changeit".toCharArray();
        KeyStore ks = KeyStore.getInstance("PKCS12");
        ks.load(null, null);
        ks.setKeyEntry("server", kp.getPrivate(), password, new Certificate[] {cert});
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, password);

        KeyStore ts = KeyStore.getInstance("PKCS12");
        ts.load(null, null);
        ts.setCertificateEntry("trusted", cert);
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(ts);

        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), tmf.getTrustManagers(), null);
        return ctx;
    }

    private static byte[] derTag(int tag, byte[] content) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(content.length + 4);
        out.write(tag);
        int len = content.length;
        if (len < 128) {
            out.write(len);
        } else if (len < 256) {
            out.write(0x81);
            out.write(len);
        } else {
            out.write(0x82);
            out.write((len >> 8) & 0xff);
            out.write(len & 0xff);
        }
        out.writeBytes(content);
        return out.toByteArray();
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.writeBytes(part);
        }
        return out.toByteArray();
    }
}
