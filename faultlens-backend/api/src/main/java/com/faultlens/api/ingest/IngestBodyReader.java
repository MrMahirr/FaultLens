package com.faultlens.api.ingest;

import jakarta.servlet.http.HttpServletRequest;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Enumeration;
import java.util.Locale;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Reads and optionally gunzips ingest request bodies within {@code faultlens.ingest.max-body-bytes}.
 *
 * <p>{@link #read(HttpServletRequest)} runs before taking a slot so a slow upload does not hold one;
 * {@link #unpack(RawBody, String)} runs inside the slot so waiting requests only hold compressed bytes.
 */
@Component
class IngestBodyReader {
    private static final int BUFFER_SIZE = 8_192;

    private final int maxBodyBytes;

    IngestBodyReader(@Value("${faultlens.ingest.max-body-bytes:5242880}") int maxBodyBytes) {
        this.maxBodyBytes = maxBodyBytes;
    }

    record RawBody(byte[] bytes, boolean gzip) {
    }

    /**
     * Checks {@code Content-Encoding} and reads at most {@code maxBodyBytes} from the network.
     * Unsupported or multiple encodings answer {@code 415 UNSUPPORTED_ENCODING}; oversized bodies
     * (declared or streamed) answer {@code 413 PAYLOAD_TOO_LARGE}.
     */
    RawBody read(HttpServletRequest request) throws IOException {
        boolean gzip = isGzip(request);
        return new RawBody(readBounded(request), gzip);
    }

    /**
     * Unpacks a gzipped body up to {@code maxBodyBytes}. Stops as soon as unpacked output passes
     * the limit ({@code 413 PAYLOAD_TOO_LARGE}) without trusting the gzip trailer size. Empty bodies
     * pass through unchanged; corrupt, truncated or non-gzip data answers {@code 400} with
     * {@code invalidCode}.
     */
    byte[] unpack(RawBody raw, String invalidCode) {
        if (!raw.gzip() || raw.bytes().length == 0) {
            return raw.bytes();
        }
        return gunzip(new ByteArrayInputStream(raw.bytes()), raw.bytes().length, invalidCode);
    }

    byte[] gunzip(InputStream source, int estimatedBytes, String invalidCode) {
        int initialCapacity = (int) Math.min(maxBodyBytes, Math.max(256L, estimatedBytes * 2L));
        ByteArrayOutputStream out = new ByteArrayOutputStream(initialCapacity);
        byte[] buffer = new byte[BUFFER_SIZE];
        int total = 0;
        try (GZIPInputStream gzip = new BoundedGzipInputStream(source, BUFFER_SIZE)) {
            while (true) {
                int toRead = Math.min(buffer.length, maxBodyBytes - total + 1);
                int read = gzip.read(buffer, 0, toRead);
                if (read == -1) {
                    return out.toByteArray();
                }
                total += read;
                if (total > maxBodyBytes) {
                    throw unpackedTooLarge();
                }
                out.write(buffer, 0, read);
            }
        } catch (IOException ex) {
            throw new IngestRejectedException(HttpStatus.BAD_REQUEST, invalidCode,
                    "Request body is not valid gzip data", null, ex);
        }
    }

    private byte[] readBounded(HttpServletRequest request) throws IOException {
        long declared = request.getContentLengthLong();
        if (declared > maxBodyBytes) {
            throw bodyTooLarge();
        }
        try (InputStream in = request.getInputStream()) {
            byte[] body = in.readNBytes(maxBodyBytes + 1);
            if (body.length > maxBodyBytes) {
                throw bodyTooLarge();
            }
            return body;
        }
    }

    private static boolean isGzip(HttpServletRequest request) {
        Enumeration<String> headers = request.getHeaders(HttpHeaders.CONTENT_ENCODING);
        if (headers == null) {
            return false;
        }
        String encoding = null;
        while (headers.hasMoreElements()) {
            String header = headers.nextElement();
            if (header == null || header.isBlank()) {
                continue;
            }
            for (String part : header.split(",", -1)) {
                String token = part.trim().toLowerCase(Locale.ROOT);
                if (token.isEmpty() || encoding != null) {
                    throw unsupportedEncoding();
                }
                encoding = token;
            }
        }
        if (encoding == null || "identity".equals(encoding)) {
            return false;
        }
        if ("gzip".equals(encoding) || "x-gzip".equals(encoding)) {
            return true;
        }
        throw unsupportedEncoding();
    }

    private IngestRejectedException bodyTooLarge() {
        return new IngestRejectedException(HttpStatus.CONTENT_TOO_LARGE, "PAYLOAD_TOO_LARGE",
                "Request body is larger than " + maxBodyBytes + " bytes");
    }

    private IngestRejectedException unpackedTooLarge() {
        return new IngestRejectedException(HttpStatus.CONTENT_TOO_LARGE, "PAYLOAD_TOO_LARGE",
                "Unpacked request body is larger than " + maxBodyBytes + " bytes");
    }

    private static IngestRejectedException unsupportedEncoding() {
        return new IngestRejectedException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_ENCODING",
                "Unsupported Content-Encoding; only gzip is supported");
    }

    // GZIPInputStream.read recurses on each empty concatenated member, so cap depth to avoid StackOverflowError.
    private static final class BoundedGzipInputStream extends GZIPInputStream {
        private static final int MAX_READ_DEPTH = 1_000;
        private int readDepth;

        private BoundedGzipInputStream(InputStream in, int size) throws IOException {
            super(in, size);
        }

        @Override
        public int read(byte[] buf, int off, int len) throws IOException {
            readDepth++;
            try {
                if (readDepth > MAX_READ_DEPTH) {
                    throw new ZipException("too many empty gzip members");
                }
                return super.read(buf, off, len);
            } finally {
                readDepth--;
            }
        }
    }
}
