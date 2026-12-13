package com.faultlens.common.tenant;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.apache.kafka.common.header.Headers;

/** Shared Kafka header encoding keeps internal tenant identity out of public event bodies. */
public final class TenantKafkaHeaders {
    public static final String WORKSPACE_ID = "faultlens-workspace-id";
    public static final String PROJECT_ID = "faultlens-project-id";

    private TenantKafkaHeaders() {
    }

    /** Writes both ids when a project scope is known. */
    public static void write(Headers headers, Long workspaceId, Long projectId) {
        if (headers == null) {
            return;
        }
        headers.remove(WORKSPACE_ID);
        headers.remove(PROJECT_ID);
        if (workspaceId != null && projectId != null) {
            headers.add(WORKSPACE_ID, bytes(workspaceId));
            headers.add(PROJECT_ID, bytes(projectId));
        }
    }

    /** Reads a complete project identity; partial headers are treated as absent. */
    public static Optional<TenantScope> read(Headers headers) {
        if (headers == null) {
            return Optional.empty();
        }
        Long workspace = read(headers, WORKSPACE_ID);
        Long project = read(headers, PROJECT_ID);
        return workspace == null || project == null ? Optional.empty()
                : Optional.of(new TenantScope(workspace, project, false));
    }

    /** A Kafka tombstone has no event body, so it has no usable tenant identity. */
    public static Optional<TenantScope> read(Headers headers, Object payload) {
        if (payload == null) {
            return Optional.empty();
        }
        return read(headers);
    }

    private static byte[] bytes(Long value) {
        return value.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static Long read(Headers headers, String name) {
        var header = headers.lastHeader(name);
        if (header == null || header.value() == null) {
            return null;
        }
        try {
            return Long.valueOf(new String(header.value(), StandardCharsets.UTF_8));
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
