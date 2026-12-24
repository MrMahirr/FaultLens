package com.faultlens.common.text;

import com.faultlens.common.dto.LogEventDto;
import java.util.HashMap;
import java.util.Map;

/**
 * Sanitizes log text and metadata before PostgreSQL storage (P11 / 23):
 * <ul>
 *   <li>strips {@code \u0000} (NUL), which PostgreSQL UTF-8 {@code TEXT}/{@code VARCHAR} columns
 *       reject with an error that would fail an entire processor batch;</li>
 *   <li>truncates {@code VARCHAR(255)} metadata columns ({@code serviceName}, {@code namespace},
 *       {@code podName}, {@code containerName}, {@code cluster}) to at most 255 characters;</li>
 *   <li>never splits a UTF-16 surrogate pair in half when truncating.</li>
 * </ul>
 */
public final class LogTextSanitizer {
    /** Column width of {@code log_entries.(service_name|namespace|pod_name|container_name|cluster)}. */
    public static final int MAX_METADATA_CHARS = 255;

    private LogTextSanitizer() {
    }

    /** Removes every NUL ({@code \u0000}) character, returning the input unchanged on the common fast path. */
    public static String stripNul(String value) {
        if (value == null || value.indexOf('\0') < 0) {
            return value;
        }
        return value.replace("\0", "");
    }

    /**
     * Truncates {@code value} to at most {@code maxChars} UTF-16 code units without splitting a
     * surrogate pair in half.
     */
    public static String truncate(String value, int maxChars) {
        if (value == null || value.length() <= maxChars) {
            return value;
        }
        if (maxChars <= 0) {
            return "";
        }
        int end = maxChars;
        if (Character.isHighSurrogate(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(0, end);
    }

    /**
     * Truncates {@code value} to at most {@code maxChars} UTF-16 code units (never splitting a
     * surrogate pair) and appends {@code "…"} when truncation occurred.
     */
    public static String truncateWithEllipsis(String value, int maxChars) {
        if (value == null || value.length() <= maxChars) {
            return value;
        }
        return truncate(value, maxChars) + "…";
    }

    /** Strips NUL characters and bounds a metadata field to {@link #MAX_METADATA_CHARS} characters. */
    public static String sanitizeMetadata(String value) {
        return truncate(stripNul(value), MAX_METADATA_CHARS);
    }

    /**
     * Sanitizes a {@link LogEventDto} in place so every path (HTTP/OTLP ingest, SSH, file, Docker,
     * Kubernetes, and any message already in Kafka) is safe for PostgreSQL storage. Leaves fields
     * untouched when already clean.
     */
    public static void sanitizeEvent(LogEventDto event) {
        if (event == null) {
            return;
        }
        String message = stripNul(event.getMessage());
        if (message != event.getMessage()) {
            event.setMessage(message);
        }
        String rawLine = stripNul(event.getRawLine());
        if (rawLine != event.getRawLine()) {
            event.setRawLine(rawLine);
        }
        String source = stripNul(event.getSource());
        if (source != event.getSource()) {
            event.setSource(source);
        }
        String nodeName = stripNul(event.getNodeName());
        if (nodeName != event.getNodeName()) {
            event.setNodeName(nodeName);
        }
        String serviceName = sanitizeMetadata(event.getServiceName());
        if (serviceName != event.getServiceName()) {
            event.setServiceName(serviceName);
        }
        String namespace = sanitizeMetadata(event.getNamespace());
        if (namespace != event.getNamespace()) {
            event.setNamespace(namespace);
        }
        String podName = sanitizeMetadata(event.getPodName());
        if (podName != event.getPodName()) {
            event.setPodName(podName);
        }
        String containerName = sanitizeMetadata(event.getContainerName());
        if (containerName != event.getContainerName()) {
            event.setContainerName(containerName);
        }
        String cluster = sanitizeMetadata(event.getCluster());
        if (cluster != event.getCluster()) {
            event.setCluster(cluster);
        }
        sanitizeLabels(event);
    }

    private static void sanitizeLabels(LogEventDto event) {
        Map<String, String> labels = event.getLabels();
        if (labels == null || labels.isEmpty()) {
            return;
        }
        boolean dirty = false;
        for (Map.Entry<String, String> entry : labels.entrySet()) {
            if ((entry.getKey() != null && entry.getKey().indexOf('\0') >= 0)
                    || (entry.getValue() != null && entry.getValue().indexOf('\0') >= 0)) {
                dirty = true;
                break;
            }
        }
        if (!dirty) {
            return;
        }
        Map<String, String> cleaned = new HashMap<>(labels.size());
        for (Map.Entry<String, String> entry : labels.entrySet()) {
            cleaned.put(stripNul(entry.getKey()), stripNul(entry.getValue()));
        }
        event.setLabels(cleaned);
    }
}
