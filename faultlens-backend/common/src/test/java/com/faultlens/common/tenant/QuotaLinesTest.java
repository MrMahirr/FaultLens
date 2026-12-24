package com.faultlens.common.tenant;

import static org.assertj.core.api.Assertions.assertThat;

import com.faultlens.common.dto.LogEventDto;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class QuotaLinesTest {

    @Test
    void nullAndEmptyEventsCountAsOneLine() {
        assertThat(QuotaLines.of(null)).isEqualTo(1L);
        assertThat(QuotaLines.of(LogEventDto.builder().build())).isEqualTo(1L);
        assertThat(QuotaLines.of(LogEventDto.builder()
                .rawLine("")
                .message("")
                .labels(Map.of())
                .build())).isEqualTo(1L);
    }

    @Test
    void countsEveryStarted4096Bytes() {
        assertThat(QuotaLines.of(LogEventDto.builder().rawLine("a").build())).isEqualTo(1L);
        assertThat(QuotaLines.of(LogEventDto.builder().rawLine("a".repeat(4096)).build())).isEqualTo(1L);
        assertThat(QuotaLines.of(LogEventDto.builder().rawLine("a".repeat(4097)).build())).isEqualTo(2L);
        assertThat(QuotaLines.of(LogEventDto.builder().rawLine("a".repeat(8192)).build())).isEqualTo(2L);
        assertThat(QuotaLines.of(LogEventDto.builder().rawLine("a".repeat(8193)).build())).isEqualTo(3L);
    }

    @Test
    void picksLongerOfRawLineAndMessageInUtf8Bytes() {
        assertThat(QuotaLines.of(LogEventDto.builder()
                .rawLine(null)
                .message("a".repeat(4097))
                .build())).isEqualTo(2L);
        assertThat(QuotaLines.of(LogEventDto.builder()
                .rawLine("short")
                .message("a".repeat(4097))
                .build())).isEqualTo(2L);
        assertThat(QuotaLines.of(LogEventDto.builder()
                .rawLine("a".repeat(4097))
                .message("short")
                .build())).isEqualTo(2L);
        // Fewer chars in message, but longer in UTF-8 bytes (2049 * 2 = 4098 > 3000).
        assertThat(QuotaLines.of(LogEventDto.builder()
                .rawLine("a".repeat(3000))
                .message("ç".repeat(2049))
                .build())).isEqualTo(2L);
    }

    @Test
    void countsMultiByteCharactersAndSurrogatePairsByUtf8Bytes() {
        // 2-byte UTF-8: 2048 * 2 = 4096, 2049 * 2 = 4098.
        assertThat(QuotaLines.of(LogEventDto.builder().rawLine("ç".repeat(2048)).build())).isEqualTo(1L);
        assertThat(QuotaLines.of(LogEventDto.builder().rawLine("ç".repeat(2049)).build())).isEqualTo(2L);

        // 3-byte UTF-8: 1365 * 3 = 4095, 1366 * 3 = 4098.
        assertThat(QuotaLines.of(LogEventDto.builder().rawLine("€".repeat(1365)).build())).isEqualTo(1L);
        assertThat(QuotaLines.of(LogEventDto.builder().rawLine("€".repeat(1366)).build())).isEqualTo(2L);

        // 4-byte UTF-8 (surrogate pair): 1024 * 4 = 4096, 1025 * 4 = 4100.
        String emoji = "\uD83D\uDE00";
        assertThat(QuotaLines.of(LogEventDto.builder().rawLine(emoji.repeat(1024)).build())).isEqualTo(1L);
        assertThat(QuotaLines.of(LogEventDto.builder().rawLine(emoji.repeat(1025)).build())).isEqualTo(2L);
    }

    @Test
    void unpairedSurrogatesMatchStringGetBytesUtf8() {
        List<String> samples = List.of(
                "\uD83D",
                "\uDE00",
                "\uD83Da",
                "a\uD83D",
                "\uDE00\uD83D",
                "\uD83D\uD83D\uDE00",
                "aç€\uD83D\uDE00\uD83D\uDE00\uD83D");

        for (String sample : samples) {
            assertThat(QuotaLines.utf8Length(sample))
                    .as("UTF-8 length for %s", sample)
                    .isEqualTo(sample.getBytes(StandardCharsets.UTF_8).length);
        }

        // Unpaired surrogate counts as 1 byte ('?'), crossing the 4096 boundary cleanly.
        assertThat(QuotaLines.of(LogEventDto.builder().rawLine("a".repeat(4095) + "\uD83D").build())).isEqualTo(1L);
        assertThat(QuotaLines.of(LogEventDto.builder().rawLine("a".repeat(4096) + "\uD83D").build())).isEqualTo(2L);
    }

    @Test
    void includesAllLabelKeysAndValuesAndToleratesNullEntries() {
        assertThat(QuotaLines.of(LogEventDto.builder()
                .rawLine("a".repeat(4000))
                .labels(Map.of("k".repeat(40), "v".repeat(56)))
                .build())).isEqualTo(1L);
        assertThat(QuotaLines.of(LogEventDto.builder()
                .rawLine("a".repeat(4000))
                .labels(Map.of("k".repeat(40), "v".repeat(57)))
                .build())).isEqualTo(2L);
        assertThat(QuotaLines.of(LogEventDto.builder()
                .rawLine("a".repeat(4090))
                .labels(Map.of("ç", "€€"))
                .build())).isEqualTo(2L);

        Map<String, String> withNulls = new HashMap<>();
        withNulls.put(null, "a");
        withNulls.put("b", null);
        assertThat(QuotaLines.of(LogEventDto.builder()
                .rawLine(null)
                .message(null)
                .labels(withNulls)
                .build())).isEqualTo(1L);
    }
}
