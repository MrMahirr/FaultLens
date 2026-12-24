package com.faultlens.api.ingest;

import com.faultlens.common.dto.LogEventDto;
import java.util.Map;
import org.springframework.kafka.support.serializer.JacksonJsonSerializer;

/**
 * Whether an event still fits into a Kafka request: the producer refuses records above
 * {@code max.request.size} (1 MiB by default), and JSON escapes a control character to 6 bytes.
 */
final class EventSizeLimit {
    /** Below 1 MiB, leaving room for the record's key, headers and overhead. */
    static final int MAX_JSON_BYTES = 1_000_000;
    private static final int MAX_BYTES_PER_CHAR = 6;
    /** Field names, id, numbers, timestamp and punctuation besides the texts counted below. */
    private static final int FIXED_BYTES = 1_024;
    /** Quotes, colon and comma of one label. */
    private static final int LABEL_BYTES = 6;

    private final JacksonJsonSerializer<LogEventDto> serializer = new JacksonJsonSerializer<>();

    /** Serialises only when the cheap upper bound does not settle it. */
    boolean fits(LogEventDto event) {
        return upperBound(event) <= MAX_JSON_BYTES
                || serializer.serialize("log-raw", event).length <= MAX_JSON_BYTES;
    }

    static long upperBound(LogEventDto event) {
        long chars = length(event.getMessage()) + length(event.getRawLine()) + length(event.getSource())
                + length(event.getServiceName()) + length(event.getNamespace()) + length(event.getPodName())
                + length(event.getContainerName()) + length(event.getCluster()) + length(event.getNodeName());
        long punctuation = FIXED_BYTES;
        for (Map.Entry<String, String> label : event.getLabels().entrySet()) {
            chars += length(label.getKey()) + length(label.getValue());
            punctuation += LABEL_BYTES;
        }
        return chars * MAX_BYTES_PER_CHAR + punctuation;
    }

    private static long length(String value) {
        return value == null ? 0 : value.length();
    }
}
