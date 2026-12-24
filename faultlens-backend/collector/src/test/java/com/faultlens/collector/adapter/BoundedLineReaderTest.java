package com.faultlens.collector.adapter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Verifies {@link BoundedLineReader} truncates endless lines without buffering them while keeping
 * standard line endings, UTF-8 decoding, EOF handling, active checks and file positions (P11 / 23).
 */
class BoundedLineReaderTest {
    private static final long TWO_HUNDRED_MB = 200L * 1024 * 1024;

    @TempDir
    Path tempDir;

    @Test
    void truncates200MbLineWithoutBufferingAndThenDeliversNormalLine() throws Exception {
        Reader generated = new EndlessPrefixReader(TWO_HUNDRED_MB, "\nnormal line\n");
        assertTimeoutPreemptively(Duration.ofSeconds(15), () -> {
            try (BoundedLineReader reader = BoundedLineReader.forReader(generated)) {
                String truncated = reader.readLine();
                String normal = reader.readLine();
                String eof = reader.readLine();

                assertThat(truncated).hasSize(BoundedLineReader.MAX_LINE_LENGTH);
                assertThat(truncated).isEqualTo("x".repeat(BoundedLineReader.MAX_LINE_LENGTH));
                assertThat(normal).isEqualTo("normal line");
                assertThat(eof).isNull();
            }
        });
    }

    @Test
    void handlesLfCrLfCrAndEmptyLinesIncludingAcrossBufferBoundary() throws Exception {
        String prefix = "a".repeat(8_191);
        String input = "one\ntwo\r\nthree\rfour\n\n\r\n" + prefix + "\r\nafter-boundary\r";
        try (BoundedLineReader reader = BoundedLineReader.forReader(new StringReader(input))) {
            assertThat(readAll(reader)).containsExactly(
                    "one", "two", "three", "four", "", "", prefix, "after-boundary");
        }
    }

    @Test
    void deliversTrailingLineWithoutNewlineAndReturnsNullOnEmptyStream() throws Exception {
        try (BoundedLineReader empty = BoundedLineReader.forReader(new StringReader(""))) {
            assertThat(empty.readLine()).isNull();
        }
        try (BoundedLineReader trailing = BoundedLineReader.forReader(new StringReader("first\nlast-without-nl"))) {
            assertThat(readAll(trailing)).containsExactly("first", "last-without-nl");
        }
    }

    @Test
    void decodesUtf8AcrossInputStreamReader() throws Exception {
        byte[] bytes = "Bağlantı hatası\r\nçözülemedi".getBytes(StandardCharsets.UTF_8);
        try (BoundedLineReader reader = BoundedLineReader.forReader(
                new InputStreamReader(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8))) {
            assertThat(readAll(reader)).containsExactly("Bağlantı hatası", "çözülemedi");
        }
    }

    @Test
    void stopsPromptlyWhileDiscardingWhenNoLongerActive() throws Exception {
        AtomicBoolean active = new AtomicBoolean(true);
        AtomicLong charsRead = new AtomicLong();
        Reader infinite = new Reader() {
            @Override
            public int read(char[] cbuf, int off, int len) {
                Arrays.fill(cbuf, off, off + len, 'x');
                if (charsRead.addAndGet(len) > 1_024 * 1_024) {
                    active.set(false);
                }
                return len;
            }

            @Override
            public void close() {
            }
        };

        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            try (BoundedLineReader reader = BoundedLineReader.forReader(infinite, active::get)) {
                assertThat(reader.readLine()).isNull();
            }
        });
        assertThat(active.get()).isFalse();
        assertThat(charsRead.get()).isGreaterThan(BoundedLineReader.MAX_LINE_LENGTH);
    }

    @Test
    void fileLineReaderPreservesPositionsEndingsUtf8TruncationAndStopWhileDiscarding() throws Exception {
        Path file = tempDir.resolve("bounded.log");
        String overlong = "a".repeat(120) + "\r\n";
        String utf8 = "Bağlantı\r";
        String boundary = "b".repeat(8_191) + "\r\n";
        String partial = "partial-without-newline";
        byte[] allBytes = (overlong + utf8 + boundary + partial).getBytes(StandardCharsets.UTF_8);
        Files.write(file, allBytes);

        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
            BoundedLineReader.FileLineReader reader = BoundedLineReader.forFile(raf, 0L, 16, () -> true);

            assertThat(reader.readLine()).isEqualTo("a".repeat(16));
            long pos1 = overlong.getBytes(StandardCharsets.UTF_8).length;
            assertThat(reader.position()).isEqualTo(pos1);

            assertThat(reader.readLine()).isEqualTo("Bağlantı");
            long pos2 = pos1 + utf8.getBytes(StandardCharsets.UTF_8).length;
            assertThat(reader.position()).isEqualTo(pos2);

            assertThat(reader.readLine()).isEqualTo("b".repeat(16));
            long pos3 = pos2 + boundary.getBytes(StandardCharsets.UTF_8).length;
            assertThat(reader.position()).isEqualTo(pos3);

            assertThat(reader.readLine()).isEqualTo("partial-without-");
            assertThat(reader.position()).isEqualTo(allBytes.length);

            assertThat(reader.readLine()).isNull();
        }

        // Exact 8192-byte IO buffer boundary split between \r (byte 8191) and \n (byte 8192).
        Path boundaryFile = tempDir.resolve("boundary.log");
        String exactPrefix = "b".repeat(8_191);
        byte[] boundaryBytes = (exactPrefix + "\r\nafter\n").getBytes(StandardCharsets.UTF_8);
        Files.write(boundaryFile, boundaryBytes);
        try (RandomAccessFile raf = new RandomAccessFile(boundaryFile.toFile(), "r")) {
            BoundedLineReader.FileLineReader reader = BoundedLineReader.forFile(raf, 0L, () -> true);
            assertThat(reader.readLine()).isEqualTo(exactPrefix);
            assertThat(reader.position()).isEqualTo(8_193L);
            assertThat(reader.readLine()).isEqualTo("after");
            assertThat(reader.position()).isEqualTo(boundaryBytes.length);
            assertThat(reader.readLine()).isNull();
        }

        // Stopping while discarding keeps position at the last delivered line.
        Path stopFile = tempDir.resolve("stop.log");
        String first = "ok\n";
        byte[] huge = new byte[first.length() + 100_000];
        System.arraycopy(first.getBytes(StandardCharsets.UTF_8), 0, huge, 0, first.length());
        Arrays.fill(huge, first.length(), huge.length, (byte) 'z');
        Files.write(stopFile, huge);

        try (RandomAccessFile raf = new RandomAccessFile(stopFile.toFile(), "r")) {
            AtomicBoolean active = new AtomicBoolean(true);
            AtomicLong checks = new AtomicLong();
            BoundedLineReader.FileLineReader reader = BoundedLineReader.forFile(raf, 0L, 16, () -> {
                if (checks.incrementAndGet() > 3) {
                    active.set(false);
                }
                return active.get();
            });

            assertThat(reader.readLine()).isEqualTo("ok");
            assertThat(reader.position()).isEqualTo(first.length());
            assertThat(reader.readLine()).isNull();
            assertThat(reader.position()).isEqualTo(first.length());
        }
    }

    private static List<String> readAll(BoundedLineReader reader) throws IOException {
        List<String> lines = new ArrayList<>();
        String line;
        while ((line = reader.readLine()) != null) {
            lines.add(line);
        }
        return lines;
    }

    /** Generates {@code prefixLength} 'x' characters followed by {@code suffix} without holding them in memory. */
    private static final class EndlessPrefixReader extends Reader {
        private long remainingPrefix;
        private final String suffix;
        private int suffixPos;

        EndlessPrefixReader(long prefixLength, String suffix) {
            this.remainingPrefix = prefixLength;
            this.suffix = suffix;
        }

        @Override
        public int read(char[] cbuf, int off, int len) {
            if (remainingPrefix > 0) {
                int n = (int) Math.min(len, remainingPrefix);
                Arrays.fill(cbuf, off, off + n, 'x');
                remainingPrefix -= n;
                return n;
            }
            if (suffixPos >= suffix.length()) {
                return -1;
            }
            int n = Math.min(len, suffix.length() - suffixPos);
            suffix.getChars(suffixPos, suffixPos + n, cbuf, off);
            suffixPos += n;
            return n;
        }

        @Override
        public void close() {
        }
    }
}
