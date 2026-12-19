package com.faultlens.collector.adapter;

import com.faultlens.collector.config.CollectorProperties;
import com.faultlens.common.exception.CollectorException;
import com.faultlens.common.net.PublicAddressGuard;
import com.faultlens.common.tenant.HostSourcePermissions;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Locale;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * SSRF guard for SSH log source targets. A private target needs two permissions: the installation's
 * ({@code faultlens.collector.ssh.allow-private-targets}) and the workspace's ({@link HostSourcePermissions}).
 *
 * <p>Without both (the default), every SSH host is resolved once and all returned IP addresses must be
 * public ({@link PublicAddressGuard}), which also refuses internal hostnames. The resolved
 * {@link InetAddress} is returned so callers connect directly to the checked IP and prevent DNS rebinding.
 */
@Slf4j
@Component
public class SshTargetPolicy {
    public static final String CODE_TARGET_NOT_ALLOWED = "SSH_TARGET_NOT_ALLOWED";
    /** The same for every reason: whether an internal name exists is nothing a caller may find out. */
    static final String MESSAGE_TARGET_NOT_ALLOWED = "SSH target could not be resolved or is not allowed";

    @FunctionalInterface
    public interface HostResolver {
        InetAddress[] resolveAll(String host) throws UnknownHostException;
    }

    /**
     * The refusal of a name that has no address. To a caller of the API it is the same as any other one;
     * a stream that already worked tells it apart, as a name server may be down for a moment.
     */
    static final class UnresolvedTargetException extends CollectorException {
        private UnresolvedTargetException() {
            super(MESSAGE_TARGET_NOT_ALLOWED, CODE_TARGET_NOT_ALLOWED);
        }
    }

    private final CollectorProperties properties;
    private final HostSourcePermissions permissions;
    private final HostResolver resolver;

    @Autowired
    public SshTargetPolicy(CollectorProperties properties, HostSourcePermissions permissions) {
        this(properties, permissions, InetAddress::getAllByName);
    }

    public SshTargetPolicy(CollectorProperties properties, HostSourcePermissions permissions, HostResolver resolver) {
        this.properties = properties;
        this.permissions = permissions;
        this.resolver = resolver;
    }

    /**
     * Resolves {@code rawHost} once and verifies every returned address when private targets are
     * disallowed.
     *
     * @param workspaceId the workspace of the source; {@code null} has no permission
     * @return the validated {@link InetAddress} to connect to directly when SSRF checks are active,
     *     or {@code null} when both the installation and the workspace may reach private targets
     * @throws CollectorException with code {@value #CODE_TARGET_NOT_ALLOWED} when the target is
     *     disallowed, or an {@link UnresolvedTargetException} with the same code and message when it
     *     cannot be resolved
     */
    public InetAddress resolveAndRequireAllowed(String rawHost, Long workspaceId) {
        String host = stripBrackets(rawHost);
        if (host == null || host.isBlank()) {
            throw new CollectorException("SSH target host is required", CODE_TARGET_NOT_ALLOWED);
        }
        if (properties.getSsh().isAllowPrivateTargets() && permissions.allowed(workspaceId)) {
            return null;
        }

        String lower = host.toLowerCase(Locale.ROOT);
        if (lower.equals("localhost") || lower.endsWith(".localhost")) {
            throw refused(host, "local name");
        }

        InetAddress[] addresses;
        try {
            addresses = resolver.resolveAll(host);
        } catch (UnknownHostException ex) {
            throw unresolved(host, "not resolvable");
        }
        if (addresses == null || addresses.length == 0) {
            throw unresolved(host, "no address");
        }
        for (InetAddress address : addresses) {
            if (!PublicAddressGuard.isPublic(address)) {
                throw refused(host, "not a public address");
            }
        }
        return addresses[0];
    }

    private static CollectorException refused(String host, String reason) {
        logRefusal(host, reason);
        return new CollectorException(MESSAGE_TARGET_NOT_ALLOWED, CODE_TARGET_NOT_ALLOWED);
    }

    private static CollectorException unresolved(String host, String reason) {
        logRefusal(host, reason);
        return new UnresolvedTargetException();
    }

    /** The reason is for the operator's log only. */
    private static void logRefusal(String host, String reason) {
        log.info("SSH target {} refused: {}", host.replaceAll("\\p{Cntrl}", "?"), reason);
    }

    private static String stripBrackets(String rawHost) {
        if (rawHost == null) {
            return null;
        }
        String trimmed = rawHost.trim();
        if (trimmed.startsWith("[") && trimmed.endsWith("]") && trimmed.length() > 2) {
            return trimmed.substring(1, trimmed.length() - 1);
        }
        return trimmed;
    }
}
