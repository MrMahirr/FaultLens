package com.faultlens.processor.parser;

/**
 * Bounds the prefix length scanned by regex-based first-line detection/parsing and normalization
 * so oversized log lines cannot stall or exhaust the shared Kafka consumer thread (P11 / 23).
 * Stored {@code message}, {@code rawLine} and {@code stackTrace} values remain untouched.
 */
public final class LogTextLimit {
    /** Maximum characters scanned when detecting or parsing a log line's header/first line. */
    public static final int MAX_PARSE_CHARS = 8_192;
    /** Maximum characters normalized for grouping fingerprints (covers full stack traces). */
    public static final int MAX_NORMALIZE_CHARS = 65_536;

    private LogTextLimit() {
    }

    /** Returns {@code text} unchanged when within {@link #MAX_PARSE_CHARS}, else its prefix. */
    public static String prefixForParse(String text) {
        return prefix(text, MAX_PARSE_CHARS);
    }

    /** Returns {@code text} unchanged when within {@link #MAX_NORMALIZE_CHARS}, else its prefix. */
    public static String prefixForNormalize(String text) {
        return prefix(text, MAX_NORMALIZE_CHARS);
    }

    private static String prefix(String text, int maxChars) {
        if (text == null || text.length() <= maxChars) {
            return text;
        }
        return text.substring(0, maxChars);
    }
}
