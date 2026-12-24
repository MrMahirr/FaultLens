package com.faultlens.api.notification;

import com.faultlens.common.net.PublicAddressGuard;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.net.ssl.SSLContext;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.DefaultSchemePortResolver;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.impl.routing.DefaultRoutePlanner;
import org.apache.hc.client5.http.ssl.DefaultClientTlsStrategy;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.apache.hc.core5.http.protocol.HttpContext;
import org.apache.hc.core5.io.CloseMode;
import org.apache.hc.core5.ssl.SSLContexts;
import org.apache.hc.core5.util.Timeout;

/**
 * Hardened outbound HTTP client for user-supplied webhooks and Slack webhooks (P11 / 23).
 *
 * <ul>
 *   <li>Resolves DNS once per connection through a {@link DnsResolver} that rejects the whole
 *       answer with {@link UnknownHostException} if <em>any</em> resolved address is non-public
 *       ({@link PublicAddressGuard#isPublic}), unless {@code allowPrivateHosts} is enabled; the
 *       original host name stays in the URI so SNI, certificate verification and {@code Host}
 *       stay intact.</li>
 *   <li>Disables redirects, automatic retries, HTTP proxies (including system properties; JVM
 *       SOCKS properties are still honoured), cookies, authentication caching, content
 *       decompression, and connection reuse between calls.</li>
 *   <li>Reads only the HTTP status line, never reads the response body, and hard-closes the
 *       connection ({@code CloseMode.IMMEDIATE}) without draining.</li>
 *   <li>Enforces an external total call deadline (default 10 s, covering DNS, connect, TLS and
 *       headers) alongside a 5 s connect timeout by cancelling the request on expiry.</li>
 * </ul>
 */
public final class WebhookHttpClient implements AutoCloseable {
    public static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(5);
    public static final Duration DEFAULT_TOTAL_DEADLINE = Duration.ofSeconds(10);
    // Connections are never reused; keep the pool high so per-project concurrency limits decide.
    static final int MAX_CONNECTIONS = 1000;

    private static final ContentType APPLICATION_JSON = ContentType.create("application/json");

    private final boolean allowPrivateHosts;
    private final Duration totalDeadline;
    private final CloseableHttpClient httpClient;
    private final ExecutorService callExecutor;

    public WebhookHttpClient(boolean allowPrivateHosts) {
        this(allowPrivateHosts, SystemDefaultDnsResolver.INSTANCE, SSLContexts.createDefault(),
                DEFAULT_CONNECT_TIMEOUT, DEFAULT_TOTAL_DEADLINE);
    }

    public WebhookHttpClient(
            boolean allowPrivateHosts,
            DnsResolver delegateDnsResolver,
            SSLContext sslContext,
            Duration connectTimeout,
            Duration totalDeadline) {
        Objects.requireNonNull(delegateDnsResolver, "delegateDnsResolver");
        Objects.requireNonNull(sslContext, "sslContext");
        Objects.requireNonNull(connectTimeout, "connectTimeout");
        Objects.requireNonNull(totalDeadline, "totalDeadline");
        if (connectTimeout.isZero() || connectTimeout.isNegative()) {
            throw new IllegalArgumentException("connectTimeout must be positive");
        }
        if (totalDeadline.isZero() || totalDeadline.isNegative()) {
            throw new IllegalArgumentException("totalDeadline must be positive");
        }
        this.allowPrivateHosts = allowPrivateHosts;
        this.totalDeadline = totalDeadline;

        DnsResolver guardedResolver = new PublicOnlyDnsResolver(delegateDnsResolver, allowPrivateHosts);
        Timeout connectTimeoutValue = Timeout.ofMilliseconds(Math.max(1L, connectTimeout.toMillis()));
        Timeout responseTimeoutValue = Timeout.ofMilliseconds(Math.max(1L, totalDeadline.toMillis()));

        PoolingHttpClientConnectionManager connectionManager = PoolingHttpClientConnectionManagerBuilder.create()
                .setDnsResolver(guardedResolver)
                .setTlsSocketStrategy(new DefaultClientTlsStrategy(sslContext))
                .setMaxConnPerRoute(MAX_CONNECTIONS)
                .setMaxConnTotal(MAX_CONNECTIONS)
                .setDefaultConnectionConfig(ConnectionConfig.custom()
                        .setConnectTimeout(connectTimeoutValue)
                        .setSocketTimeout(responseTimeoutValue)
                        .build())
                .build();

        RequestConfig requestConfig = RequestConfig.custom()
                .setRedirectsEnabled(false)
                .setAuthenticationEnabled(false)
                .setConnectionRequestTimeout(connectTimeoutValue)
                .setResponseTimeout(responseTimeoutValue)
                .build();

        this.httpClient = HttpClients.custom()
                .setConnectionManager(connectionManager)
                .setRoutePlanner(new DirectOnlyRoutePlanner())
                .setDefaultRequestConfig(requestConfig)
                .setConnectionReuseStrategy((request, response, context) -> false)
                .disableRedirectHandling()
                .disableAutomaticRetries()
                .disableCookieManagement()
                .disableAuthCaching()
                .disableConnectionState()
                .disableContentCompression()
                .disableDefaultUserAgent()
                .build();

        this.callExecutor = Executors.newVirtualThreadPerTaskExecutor();
    }

    /**
     * Sends one JSON POST request and returns only the HTTP status code without reading the
     * response body. The underlying connection is closed hard immediately after headers arrive
     * or when the total deadline expires.
     */
    public int postJson(String url, String jsonBody, Map<String, String> headers)
            throws IOException, InterruptedException {
        if (!WebhookUrls.hasAllowedSyntax(url, allowPrivateHosts)) {
            throw new IllegalArgumentException("Refusing webhook URL with disallowed syntax");
        }
        HttpPost request = new HttpPost(URI.create(url.trim()));
        request.setEntity(new ByteArrayEntity(jsonBody.getBytes(StandardCharsets.UTF_8), APPLICATION_JSON));
        if (headers != null) {
            headers.forEach(request::setHeader);
        }

        Future<Integer> future = callExecutor.submit(() -> executeStatusOnly(request));
        try {
            return future.get(totalDeadline.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException ex) {
            request.cancel();
            future.cancel(true);
            throw new IOException("Webhook call exceeded total deadline of " + totalDeadline.toMillis() + " ms", ex);
        } catch (InterruptedException ex) {
            request.cancel();
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw ex;
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof IOException io) {
                throw io;
            }
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new IOException("Webhook call failed", cause);
        }
    }

    private int executeStatusOnly(HttpPost request) throws IOException {
        // executeOpen returns as soon as response headers arrive without draining the entity;
        // cancelling the request immediately after reading the status code hard-closes the
        // endpoint (CloseMode.IMMEDIATE) so a stalling or endless body is never consumed.
        ClassicHttpResponse response = httpClient.executeOpen(null, request, null);
        int status;
        try {
            status = response.getCode();
        } catch (Throwable ex) {
            request.cancel();
            try {
                response.close();
            } catch (IOException closeEx) {
                ex.addSuppressed(closeEx);
            }
            throw ex;
        }
        try {
            request.cancel();
        } finally {
            try {
                response.close();
            } catch (IOException ignored) {
                // Closing after request.cancel() may try to drain the closed socket;
                // the status code is already known and the endpoint is discarded.
            }
        }
        return status;
    }

    @Override
    public void close() {
        callExecutor.shutdownNow();
        httpClient.close(CloseMode.IMMEDIATE);
    }

    /** Resolves once per connection and rejects the host if any resolved address is non-public. */
    static final class PublicOnlyDnsResolver implements DnsResolver {
        private final DnsResolver delegate;
        private final boolean allowPrivateHosts;

        PublicOnlyDnsResolver(DnsResolver delegate, boolean allowPrivateHosts) {
            this.delegate = delegate;
            this.allowPrivateHosts = allowPrivateHosts;
        }

        @Override
        public InetAddress[] resolve(String host) throws UnknownHostException {
            InetAddress[] addresses = delegate.resolve(host);
            if (addresses == null || addresses.length == 0) {
                throw new UnknownHostException("No addresses resolved for host: " + host);
            }
            if (!allowPrivateHosts) {
                for (InetAddress address : addresses) {
                    if (!PublicAddressGuard.isPublic(address)) {
                        throw new UnknownHostException("Host resolves to a non-public address: " + host);
                    }
                }
            }
            return addresses;
        }

        @Override
        public String resolveCanonicalHostname(String host) throws UnknownHostException {
            resolve(host);
            return host;
        }
    }

    /** Direct connections only: never uses any HTTP proxy or HTTP system proxy properties. */
    private static final class DirectOnlyRoutePlanner extends DefaultRoutePlanner {
        DirectOnlyRoutePlanner() {
            super(DefaultSchemePortResolver.INSTANCE);
        }

        @Override
        protected HttpHost determineProxy(HttpHost target, HttpContext context) {
            return null;
        }
    }
}
