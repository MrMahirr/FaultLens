package com.faultlens.collector.adapter;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/**
 * Reads lines up to a fixed length and discards any remaining data on an overlong line up to the
 * next line terminator without buffering it (P11 / 23).
 *
 * <p>Preserves standard {@code \n}, {@code \r\n} and {@code \r} line endings, delivers a trailing
 * line without a terminator at end of stream, and stops promptly while reading or discarding when
 * {@code active} becomes {@code false}.
 */
public final class BoundedLineReader implements Closeable {
    /** Maximum characters (or bytes for file reading) retained per line. */
    public static final int MAX_LINE_LENGTH = 65_536;
    private static final int IO_BUFFER_SIZE = 8_192;

    private final Reader reader;
    private final int maxChars;
    private final BooleanSupplier active;
    private final char[] buffer = new char[IO_BUFFER_SIZE];
    private int pos;
    private int limit;
    private boolean skipNextLf;

    private BoundedLineReader(Reader reader, int maxChars, BooleanSupplier active) {
        if (maxChars <= 0) {
            throw new IllegalArgumentException("maxChars must be positive");
        }
        this.reader = Objects.requireNonNull(reader, "reader");
        this.maxChars = maxChars;
        this.active = active == null ? () -> true : active;
    }

    public static BoundedLineReader forReader(Reader reader) {
        return new BoundedLineReader(reader, MAX_LINE_LENGTH, () -> true);
    }

    public static BoundedLineReader forReader(Reader reader, BooleanSupplier active) {
        return new BoundedLineReader(reader, MAX_LINE_LENGTH, active);
    }

    public static BoundedLineReader forReader(Reader reader, int maxChars, BooleanSupplier active) {
        return new BoundedLineReader(reader, maxChars, active);
    }

    public static FileLineReader forFile(RandomAccessFile file, long startOffset, BooleanSupplier active) {
        return new FileLineReader(file, startOffset, MAX_LINE_LENGTH, active);
    }

    public static FileLineReader forFile(RandomAccessFile file, long startOffset, int maxBytes,
                                         BooleanSupplier active) {
        return new FileLineReader(file, startOffset, maxBytes, active);
    }

    /** Decodes at most {@link #MAX_LINE_LENGTH} bytes as UTF-8 without allocating for the tail. */
    public static String decodeBounded(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return "";
        }
        return new String(bytes, 0, Math.min(bytes.length, MAX_LINE_LENGTH), StandardCharsets.UTF_8);
    }

    /**
     * Reads the next line, truncated to {@code maxChars}, or returns {@code null} on end of stream
     * or when {@code active} becomes {@code false}.
     */
    public String readLine() throws IOException {
        StringBuilder line = null;
        boolean discarding = false;
        boolean sawAny = false;

        while (true) {
            if (pos >= limit) {
                if (!active.getAsBoolean()) {
                    return null;
                }
                if (!fill()) {
                    if (!active.getAsBoolean()) {
                        return null;
                    }
                    return sawAny ? (line == null ? "" : line.toString()) : null;
                }
            }

            if (skipNextLf) {
                skipNextLf = false;
                if (buffer[pos] == '\n') {
                    pos++;
                    continue;
                }
            }

            int start = pos;
            while (pos < limit) {
                char c = buffer[pos];
                if (c == '\n' || c == '\r') {
                    if (!discarding && pos > start) {
                        if (line == null) {
                            line = new StringBuilder(Math.min(pos - start, maxChars));
                        }
                        appendBounded(line, buffer, start, pos - start);
                    }
                    pos++;
                    if (c == '\r') {
                        skipNextLf = true;
                    }
                    return line == null ? "" : line.toString();
                }
                pos++;
            }

            sawAny = true;
            if (!discarding) {
                int chunkLen = limit - start;
                if (line == null) {
                    line = new StringBuilder(Math.min(chunkLen, maxChars));
                }
                int remaining = maxChars - line.length();
                if (remaining > 0) {
                    line.append(buffer, start, Math.min(chunkLen, remaining));
                }
                if (line.length() >= maxChars) {
                    discarding = true;
                }
            }
        }
    }

    private void appendBounded(StringBuilder line, char[] src, int offset, int length) {
        int remaining = maxChars - line.length();
        if (remaining > 0) {
            line.append(src, offset, Math.min(length, remaining));
        }
    }

    private boolean fill() throws IOException {
        int read;
        do {
            if (!active.getAsBoolean()) {
                return false;
            }
            read = reader.read(buffer, 0, buffer.length);
        } while (read == 0);
        if (read < 0) {
            return false;
        }
        pos = 0;
        limit = read;
        return true;
    }

    @Override
    public void close() throws IOException {
        reader.close();
    }

    /**
     * Bounded UTF-8 line reader over a {@link RandomAccessFile} that tracks the exact byte offset
     * of the last delivered line for checkpointing without keeping overlong lines in memory.
     */
    public static final class FileLineReader {
        private final RandomAccessFile file;
        private final int maxBytes;
        private final BooleanSupplier active;
        private final byte[] buffer = new byte[IO_BUFFER_SIZE];
        private int pos;
        private int limit;
        private long cursor;
        private long deliveredPosition;

        private FileLineReader(RandomAccessFile file, long startOffset, int maxBytes, BooleanSupplier active) {
            if (maxBytes <= 0) {
                throw new IllegalArgumentException("maxBytes must be positive");
            }
            this.file = Objects.requireNonNull(file, "file");
            this.maxBytes = maxBytes;
            this.active = active == null ? () -> true : active;
            this.cursor = startOffset;
            this.deliveredPosition = startOffset;
        }

        /** Byte offset immediately following the last line returned by {@link #readLine()}. */
        public long position() {
            return deliveredPosition;
        }

        /**
         * Reads the next line, keeping at most {@code maxBytes} raw bytes and decoding as UTF-8, or
         * returns {@code null} on end of file or when {@code active} becomes {@code false}.
         */
        public String readLine() throws IOException {
            ByteArrayOutputStream line = null;
            boolean discarding = false;
            boolean sawAny = false;

            while (true) {
                if (pos >= limit) {
                    if (!active.getAsBoolean()) {
                        return null;
                    }
                    if (!fill()) {
                        if (!active.getAsBoolean()) {
                            return null;
                        }
                        if (!sawAny) {
                            return null;
                        }
                        deliveredPosition = cursor;
                        return decode(line);
                    }
                }

                int start = pos;
                while (pos < limit) {
                    byte b = buffer[pos];
                    if (b == '\n' || b == '\r') {
                        if (!discarding && pos > start) {
                            if (line == null) {
                                line = new ByteArrayOutputStream(Math.min(pos - start, maxBytes));
                            }
                            writeBounded(line, buffer, start, pos - start);
                        }
                        pos++;
                        cursor += (pos - start);
                        if (b == '\r') {
                            consumeFollowingLf();
                        }
                        deliveredPosition = cursor;
                        return decode(line);
                    }
                    pos++;
                }

                int chunkLen = limit - start;
                cursor += chunkLen;
                sawAny = true;
                if (!discarding) {
                    if (line == null) {
                        line = new ByteArrayOutputStream(Math.min(chunkLen, maxBytes));
                    }
                    int remaining = maxBytes - line.size();
                    if (remaining > 0) {
                        line.write(buffer, start, Math.min(chunkLen, remaining));
                    }
                    if (line.size() >= maxBytes) {
                        discarding = true;
                    }
                }
            }
        }

        private void consumeFollowingLf() throws IOException {
            if (pos >= limit && !fillRaw()) {
                return;
            }
            if (buffer[pos] == '\n') {
                pos++;
                cursor++;
            }
        }

        private void writeBounded(ByteArrayOutputStream line, byte[] src, int offset, int length) {
            int remaining = maxBytes - line.size();
            if (remaining > 0) {
                line.write(src, offset, Math.min(length, remaining));
            }
        }

        private static String decode(ByteArrayOutputStream line) {
            return line == null ? "" : line.toString(StandardCharsets.UTF_8);
        }

        private boolean fill() throws IOException {
            if (!active.getAsBoolean()) {
                return false;
            }
            return fillRaw();
        }

        private boolean fillRaw() throws IOException {
            int read = file.read(buffer, 0, buffer.length);
            if (read <= 0) {
                return false;
            }
            pos = 0;
            limit = read;
            return true;
        }
    }
}
