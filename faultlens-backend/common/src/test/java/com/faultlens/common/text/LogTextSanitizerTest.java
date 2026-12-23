package com.faultlens.common.text;

import static org.assertj.core.api.Assertions.assertThat;

import com.faultlens.common.dto.LogEventDto;
import java.util.Map;
import org.junit.jupiter.api.Test;

class LogTextSanitizerTest {

    @Test
    void stripsNulCharactersAndReturnsSameReferenceWhenClean() {
        String clean = "ordinary log line";
        assertThat(LogTextSanitizer.stripNul(clean)).isSameAs(clean);
        assertThat(LogTextSanitizer.stripNul("a\u0000b\u0000c")).isEqualTo("abc");
        assertThat(LogTextSanitizer.stripNul(null)).isNull();
    }

    @Test
    void truncatesWithoutSplittingSurrogatePairs() {
        String emoji = "\uD83D\uDE00"; // 2 UTF-16 code units
        // High surrogate at index 254, low surrogate at index 255 -> must step back to 254.
        String straddling = "a".repeat(254) + emoji + "tail";
        String cut = LogTextSanitizer.truncate(straddling, 255);
        assertThat(cut).isEqualTo("a".repeat(254));
        assertThat(Character.isHighSurrogate(cut.charAt(cut.length() - 1))).isFalse();

        // Complete surrogate pair ends at index 254 (253..254) -> kept intact.
        String fits = "a".repeat(253) + emoji + "tail";
        assertThat(LogTextSanitizer.truncate(fits, 255)).isEqualTo("a".repeat(253) + emoji);

        // With ellipsis, surrogate pair straddling the boundary is also not split.
        String withEllipsis = LogTextSanitizer.truncateWithEllipsis("a".repeat(4) + emoji + "x", 5);
        assertThat(withEllipsis).isEqualTo("aaaa…");
    }

    @Test
    void sanitizesEventMetadataAndNulInFieldsAndImmutableLabels() {
        LogEventDto event = LogEventDto.builder()
                .message("hello\u0000world")
                .rawLine("raw\u0000line")
                .source("ssh\u0000")
                .podName("p".repeat(300))
                .serviceName("s\u0000" + "x".repeat(260))
                .namespace("n".repeat(300))
                .containerName("c".repeat(300))
                .cluster("k".repeat(300))
                .labels(Map.of("k\u0000ey", "val\u0000ue", "sourceId", "5"))
                .build();

        LogTextSanitizer.sanitizeEvent(event);

        assertThat(event.getMessage()).isEqualTo("helloworld");
        assertThat(event.getRawLine()).isEqualTo("rawline");
        assertThat(event.getSource()).isEqualTo("ssh");
        assertThat(event.getPodName()).hasSize(255);
        assertThat(event.getServiceName()).hasSize(255).doesNotContain("\u0000");
        assertThat(event.getNamespace()).hasSize(255);
        assertThat(event.getContainerName()).hasSize(255);
        assertThat(event.getCluster()).hasSize(255);
        assertThat(event.getLabels()).containsEntry("key", "value").containsEntry("sourceId", "5");
    }
}
