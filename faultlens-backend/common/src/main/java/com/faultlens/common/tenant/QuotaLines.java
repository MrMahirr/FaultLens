package com.faultlens.common.tenant;

import com.faultlens.common.dto.LogEventDto;
import java.util.Map;

/**
 * Maps a log event to daily quota lines: every started 4 KB of UTF-8 text and labels counts as
 * one line, so oversized events cannot fill the shared disk within a workspace's line quota.
 */
public final class QuotaLines {
    public static final int BYTES_PER_LINE = 4096;

    private QuotaLines() {
    }

    /** The lines of {@code event}: {@link #ofBytes} of {@link #bytesOf}. Null-safe. */
    public static long of(LogEventDto event) {
        return ofBytes(bytesOf(event));
    }

    /** {@code max(1, ceil(bytes / 4096))}. */
    public static long ofBytes(long bytes) {
        return bytes <= 0 ? 1L : ((bytes - 1) / BYTES_PER_LINE) + 1;
    }

    /**
     * The measured size of {@code event}: the UTF-8 length of the event text ({@code rawLine}, or
     * {@code message} if longer or {@code rawLine} is null) plus all label keys and values. Null-safe.
     */
    public static long bytesOf(LogEventDto event) {
        if (event == null) {
            return 0L;
        }
        String rawLine = event.getRawLine();
        String message = event.getMessage();
        long bytes = rawLine == message
                ? utf8Length(rawLine)
                : Math.max(utf8Length(rawLine), utf8Length(message));

        Map<String, String> labels = event.getLabels();
        if (labels != null) {
            for (Map.Entry<String, String> entry : labels.entrySet()) {
                bytes += utf8Length(entry.getKey());
                bytes += utf8Length(entry.getValue());
            }
        }
        return bytes;
    }

    /**
     * Computes the UTF-8 byte length without allocating a copy of {@code value}. Unpaired
     * surrogates count as 1 byte, matching {@code String.getBytes(StandardCharsets.UTF_8)}.
     */
    static long utf8Length(String value) {
        if (value == null || value.isEmpty()) {
            return 0L;
        }
        long bytes = 0;
        int len = value.length();
        for (int i = 0; i < len; i++) {
            char c = value.charAt(i);
            if (c < 0x80) {
                bytes += 1;
            } else if (c < 0x800) {
                bytes += 2;
            } else if (Character.isSurrogate(c)) {
                if (Character.isHighSurrogate(c) && i + 1 < len && Character.isLowSurrogate(value.charAt(i + 1))) {
                    bytes += 4;
                    i++;
                } else {
                    // String.getBytes(UTF_8) replaces unpaired surrogates with '?' (1 byte).
                    bytes += 1;
                }
            } else {
                bytes += 3;
            }
        }
        return bytes;
    }
}
