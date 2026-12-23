package com.faultlens.api.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.faultlens.common.tenant.TenantContext;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import tools.jackson.databind.ObjectMapper;

class IngestBodyReaderTest {
    private static final int LIMIT = 1_024;
    private final IngestBodyReader reader = new IngestBodyReader(LIMIT);

    private static MockHttpServletRequest request(byte[] body, String... contentEncodings) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setContent(body);
        for (String encoding : contentEncodings) {
            request.addHeader(HttpHeaders.CONTENT_ENCODING, encoding);
        }
        return request;
    }

    private static byte[] gzip(byte[] data) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
            gz.write(data);
        }
        return out.toByteArray();
    }

    private static byte[] gzipZeros(int totalBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] chunk = new byte[65_536];
        try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
            int remaining = totalBytes;
            while (remaining > 0) {
                int n = Math.min(chunk.length, remaining);
                gz.write(chunk, 0, n);
                remaining -= n;
            }
        }
        return out.toByteArray();
    }

    @Test
    void readsPlainBodyWhenContentEncodingIsAbsentOrEmpty() throws IOException {
        byte[] payload = "[{\"message\":\"hello\"}]".getBytes(StandardCharsets.UTF_8);

        IngestBodyReader.RawBody absent = reader.read(request(payload));
        assertThat(absent.gzip()).isFalse();
        assertThat(reader.unpack(absent, "INVALID_JSON")).isEqualTo(payload);

        IngestBodyReader.RawBody empty = reader.read(request(payload, ""));
        assertThat(empty.gzip()).isFalse();
        assertThat(reader.unpack(empty, "INVALID_JSON")).isEqualTo(payload);

        IngestBodyReader.RawBody blank = reader.read(request(payload, "   "));
        assertThat(blank.gzip()).isFalse();
        assertThat(reader.unpack(blank, "INVALID_JSON")).isEqualTo(payload);
    }

    @Test
    void readsIdentityEncodingAsPlain() throws IOException {
        byte[] payload = "[{\"message\":\"plain\"}]".getBytes(StandardCharsets.UTF_8);

        for (String header : new String[] {"identity", "IDENTITY", " Identity "}) {
            IngestBodyReader.RawBody raw = reader.read(request(payload, header));
            assertThat(raw.gzip()).as(header).isFalse();
            assertThat(reader.unpack(raw, "INVALID_JSON")).isEqualTo(payload);
        }
    }

    @Test
    void unpacksGzipUpperCaseAndXGzip() throws IOException {
        byte[] payload = "[{\"message\":\"compressed\"}]".getBytes(StandardCharsets.UTF_8);
        byte[] compressed = gzip(payload);

        for (String header : new String[] {"gzip", "GZIP", "Gzip", "x-gzip", "X-GZIP", " gzip "}) {
            IngestBodyReader.RawBody raw = reader.read(request(compressed, header));
            assertThat(raw.gzip()).as(header).isTrue();
            assertThat(raw.bytes()).isEqualTo(compressed); // not unpacked before taking a slot
            assertThat(reader.unpack(raw, "INVALID_JSON")).isEqualTo(payload);
        }
    }

    @Test
    void rejectsUnsupportedEncodingWith415() {
        byte[] payload = "{}".getBytes(StandardCharsets.UTF_8);

        for (String header : new String[] {"br", "deflate", "zstd", "compress"}) {
            assertThatThrownBy(() -> reader.read(request(payload, header))).as(header)
                    .isInstanceOfSatisfying(IngestRejectedException.class, ex -> {
                        assertThat(ex.getStatus()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
                        assertThat(ex.getErrorCode()).isEqualTo("UNSUPPORTED_ENCODING");
                    });
        }
    }

    @Test
    void rejectsMultipleEncodingsWith415() {
        byte[] payload = "{}".getBytes(StandardCharsets.UTF_8);

        for (String[] headers : new String[][] {
                {"gzip, br"},
                {"gzip, gzip"},
                {"identity, gzip"},
                {"gzip, identity"},
                {"gzip,"},
                {","},
                {"gzip", "deflate"},
                {"gzip", "gzip"},
                {"identity", "gzip"}
        }) {
            assertThatThrownBy(() -> reader.read(request(payload, headers))).as(Arrays.toString(headers))
                    .isInstanceOfSatisfying(IngestRejectedException.class, ex -> {
                        assertThat(ex.getStatus()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
                        assertThat(ex.getErrorCode()).isEqualTo("UNSUPPORTED_ENCODING");
                    });
        }
    }

    @Test
    void rejectsGzipBombWithoutReadingAllOfIt() throws IOException {
        byte[] bomb = gzipZeros(200 * 1024 * 1024); // ~200 KB compressed, 200 MB unpacked
        IngestBodyReader fiveMb = new IngestBodyReader(5 * 1024 * 1024);

        IngestBodyReader.RawBody raw = fiveMb.read(request(bomb, "gzip"));
        assertThatThrownBy(() -> fiveMb.unpack(raw, "INVALID_JSON"))
                .isInstanceOfSatisfying(IngestRejectedException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(HttpStatus.CONTENT_TOO_LARGE);
                    assertThat(ex.getErrorCode()).isEqualTo("PAYLOAD_TOO_LARGE");
                    assertThat(ex.getMessage()).containsIgnoringCase("unpacked");
                });

        CountingInputStream counting = new CountingInputStream(new ByteArrayInputStream(bomb));
        assertThatThrownBy(() -> fiveMb.gunzip(counting, bomb.length, "INVALID_JSON"))
                .isInstanceOfSatisfying(IngestRejectedException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(HttpStatus.CONTENT_TOO_LARGE);
                    assertThat(ex.getErrorCode()).isEqualTo("PAYLOAD_TOO_LARGE");
                });
        assertThat(counting.bytesRead()).isLessThan(bomb.length / 4L);
    }

    @Test
    void rejectsTruncatedAndCorruptGzipWithEndpointErrorCode() throws IOException {
        byte[] compressed = gzip("{\"message\":\"hello world\"}".repeat(10).getBytes(StandardCharsets.UTF_8));
        byte[] truncatedHalf = Arrays.copyOf(compressed, compressed.length / 2);
        byte[] truncatedTrailer = Arrays.copyOf(compressed, compressed.length - 4);
        byte[] corruptTrailer = compressed.clone();
        corruptTrailer[corruptTrailer.length - 1] ^= 0x01;

        for (byte[] bad : new byte[][] {truncatedHalf, truncatedTrailer, corruptTrailer}) {
            IngestBodyReader.RawBody raw = reader.read(request(bad, "gzip"));
            assertThatThrownBy(() -> reader.unpack(raw, "INVALID_JSON"))
                    .isInstanceOfSatisfying(IngestRejectedException.class, ex -> {
                        assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                        assertThat(ex.getErrorCode()).isEqualTo("INVALID_JSON");
                    });
            assertThatThrownBy(() -> reader.unpack(raw, "INVALID_OTLP"))
                    .isInstanceOfSatisfying(IngestRejectedException.class, ex -> {
                        assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                        assertThat(ex.getErrorCode()).isEqualTo("INVALID_OTLP");
                    });
        }
    }

    @Test
    void rejectsNonGzipBodyWithEndpointErrorCode() throws IOException {
        byte[] plain = "[{\"message\":\"not actually gzip\"}]".getBytes(StandardCharsets.UTF_8);
        IngestBodyReader.RawBody raw = reader.read(request(plain, "gzip"));

        assertThatThrownBy(() -> reader.unpack(raw, "INVALID_JSON"))
                .isInstanceOfSatisfying(IngestRejectedException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(ex.getErrorCode()).isEqualTo("INVALID_JSON");
                });
        assertThatThrownBy(() -> reader.unpack(raw, "INVALID_OTLP"))
                .isInstanceOfSatisfying(IngestRejectedException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(ex.getErrorCode()).isEqualTo("INVALID_OTLP");
                });
    }

    @Test
    void acceptsExactlyAtLimitAndRejectsOneByteOver() throws IOException {
        byte[] exact = new byte[LIMIT];
        Arrays.fill(exact, (byte) 'a');
        byte[] over = new byte[LIMIT + 1];
        Arrays.fill(over, (byte) 'a');

        // Plain body: declared and streamed
        assertThat(reader.unpack(reader.read(request(exact)), "INVALID_JSON")).hasSize(LIMIT);
        assertThatThrownBy(() -> reader.read(request(over)))
                .isInstanceOfSatisfying(IngestRejectedException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(HttpStatus.CONTENT_TOO_LARGE);
                    assertThat(ex.getErrorCode()).isEqualTo("PAYLOAD_TOO_LARGE");
                });
        MockHttpServletRequest streamedOver = new MockHttpServletRequest() {
            @Override
            public long getContentLengthLong() {
                return -1L;
            }
        };
        streamedOver.setContent(over);
        assertThatThrownBy(() -> reader.read(streamedOver))
                .isInstanceOfSatisfying(IngestRejectedException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(HttpStatus.CONTENT_TOO_LARGE);
                    assertThat(ex.getErrorCode()).isEqualTo("PAYLOAD_TOO_LARGE");
                });

        // Gzip unpacked size: exactly at limit vs one byte over
        IngestBodyReader.RawBody exactGz = reader.read(request(gzip(exact), "gzip"));
        assertThat(reader.unpack(exactGz, "INVALID_JSON")).isEqualTo(exact);

        IngestBodyReader.RawBody overGz = reader.read(request(gzip(over), "gzip"));
        assertThatThrownBy(() -> reader.unpack(overGz, "INVALID_JSON"))
                .isInstanceOfSatisfying(IngestRejectedException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(HttpStatus.CONTENT_TOO_LARGE);
                    assertThat(ex.getErrorCode()).isEqualTo("PAYLOAD_TOO_LARGE");
                    assertThat(ex.getMessage()).containsIgnoringCase("unpacked");
                });

        // Compressed wire size over limit is rejected before unpacking
        byte[] largeWire = new byte[LIMIT + 1];
        assertThatThrownBy(() -> reader.read(request(largeWire, "gzip")))
                .isInstanceOfSatisfying(IngestRejectedException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(HttpStatus.CONTENT_TOO_LARGE);
                    assertThat(ex.getErrorCode()).isEqualTo("PAYLOAD_TOO_LARGE");
                });
    }

    @Test
    void emptyBodyPassesThroughUnchanged() throws IOException {
        assertThat(reader.unpack(reader.read(request(new byte[0])), "INVALID_JSON")).isEmpty();
        assertThat(reader.unpack(reader.read(request(new byte[0], "gzip")), "INVALID_JSON")).isEmpty();
        assertThat(reader.unpack(reader.read(request(gzip(new byte[0]), "gzip")), "INVALID_JSON")).isEmpty();
    }

    @Test
    void rejectsManyEmptyConcatenatedGzipMembersWith400() throws IOException {
        byte[] emptyMember = gzip(new byte[0]);
        byte[] manyEmpty = new byte[emptyMember.length * 100_000];
        for (int i = 0; i < 100_000; i++) {
            System.arraycopy(emptyMember, 0, manyEmpty, i * emptyMember.length, emptyMember.length);
        }
        IngestBodyReader fiveMb = new IngestBodyReader(5 * 1024 * 1024);

        IngestBodyReader.RawBody raw = fiveMb.read(request(manyEmpty, "gzip"));
        assertThatThrownBy(() -> fiveMb.unpack(raw, "INVALID_JSON"))
                .isInstanceOfSatisfying(IngestRejectedException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(ex.getErrorCode()).isEqualTo("INVALID_JSON");
                });
        assertThatThrownBy(() -> fiveMb.unpack(raw, "INVALID_OTLP"))
                .isInstanceOfSatisfying(IngestRejectedException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(ex.getErrorCode()).isEqualTo("INVALID_OTLP");
                });
    }

    @Test
    void unpacksConcatenatedNonEmptyGzipMembers() throws IOException {
        ByteArrayOutputStream combined = new ByteArrayOutputStream();
        combined.write(gzip("first ".getBytes(StandardCharsets.UTF_8)));
        combined.write(gzip("second ".getBytes(StandardCharsets.UTF_8)));
        combined.write(gzip("third".getBytes(StandardCharsets.UTF_8)));

        IngestBodyReader.RawBody raw = reader.read(request(combined.toByteArray(), "gzip"));
        assertThat(reader.unpack(raw, "INVALID_JSON"))
                .isEqualTo("first second third".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void controllerUsesEndpointSpecificInvalidCodesAndReleasesSlot() {
        IngestService service = mock(IngestService.class);
        ObjectMapper mapper = new ObjectMapper();
        IngestSlots slots = new IngestSlots(1, 1, Duration.ofMillis(50));
        IngestController controller = new IngestController(service, new JsonLogDecoder(mapper, 10),
                new OtlpLogDecoder(mapper, 10), slots, reader, 1_000_000);
        byte[] notGzip = "not gzip".getBytes(StandardCharsets.UTF_8);

        assertThatThrownBy(() -> TenantContext.runAs(1L, 2L, () -> {
            try {
                return controller.ingestJson(request(notGzip, "gzip"));
            } catch (IOException ex) {
                throw new RuntimeException(ex);
            }
        })).isInstanceOfSatisfying(IngestRejectedException.class, ex -> {
            assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(ex.getErrorCode()).isEqualTo("INVALID_JSON");
        });

        assertThatThrownBy(() -> TenantContext.runAs(1L, 2L, () -> {
            try {
                return controller.ingestOtlpProtobuf(request(notGzip, "gzip"));
            } catch (IOException ex) {
                throw new RuntimeException(ex);
            }
        })).isInstanceOfSatisfying(IngestRejectedException.class, ex -> {
            assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(ex.getErrorCode()).isEqualTo("INVALID_OTLP");
        });

        assertThatThrownBy(() -> TenantContext.runAs(1L, 2L, () -> {
            try {
                return controller.ingestOtlpJson(request(notGzip, "gzip"));
            } catch (IOException ex) {
                throw new RuntimeException(ex);
            }
        })).isInstanceOfSatisfying(IngestRejectedException.class, ex -> {
            assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(ex.getErrorCode()).isEqualTo("INVALID_OTLP");
        });

        assertThat(slots.trackedWorkspaces()).isZero();
    }

    private static final class CountingInputStream extends FilterInputStream {
        private long bytesRead;

        private CountingInputStream(InputStream in) {
            super(in);
        }

        @Override
        public int read() throws IOException {
            int value = super.read();
            if (value != -1) {
                bytesRead++;
            }
            return value;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int count = super.read(b, off, len);
            if (count > 0) {
                bytesRead += count;
            }
            return count;
        }

        long bytesRead() {
            return bytesRead;
        }
    }
}
