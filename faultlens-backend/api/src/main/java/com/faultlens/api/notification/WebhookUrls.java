package com.faultlens.api.notification;

import com.faultlens.common.net.PublicAddressGuard;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Locale;

/**
 * SSRF guard for user-supplied webhook URLs (any role may configure one for themselves).
 *
 * <p>Only {@code https} URLs without credentials whose host resolves exclusively to public
 * addresses are accepted, unless private hosts are explicitly allowed for on-prem receivers.
 * Checked when the URL is saved and again before every send (DNS can change in between);
 * redirects are never followed.
 */
public final class WebhookUrls {
    private WebhookUrls() {
    }

    /**
     * Checks scheme, host presence, absence of credentials, and reserved local/internal hostnames
     * without performing a DNS lookup. Used at send time so the HTTP client's {@code DnsResolver}
     * performs the single DNS resolution per connection.
     */
    public static boolean hasAllowedSyntax(String url, boolean allowPrivateHosts) {
        if (url == null || url.isBlank()) {
            return false;
        }
        URI uri;
        try {
            uri = URI.create(url.trim());
        } catch (RuntimeException ex) {
            return false;
        }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getRawUserInfo() != null) {
            return false;
        }
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if (host.equals("localhost") || host.endsWith(".localhost") || host.endsWith(".internal")) {
            return allowPrivateHosts;
        }
        return true;
    }

    public static boolean isAllowed(String url, boolean allowPrivateHosts) {
        if (!hasAllowedSyntax(url, allowPrivateHosts)) {
            return false;
        }
        if (allowPrivateHosts) {
            return true;
        }
        String host = URI.create(url.trim()).getHost().toLowerCase(Locale.ROOT);
        try {
            InetAddress[] addresses = InetAddress.getAllByName(host);
            for (InetAddress address : addresses) {
                if (!PublicAddressGuard.isPublic(address)) {
                    return false;
                }
            }
            return addresses.length > 0;
        } catch (UnknownHostException ex) {
            return false;
        }
    }
}
