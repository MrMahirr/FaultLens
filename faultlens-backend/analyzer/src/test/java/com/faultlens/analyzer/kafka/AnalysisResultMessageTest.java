package com.faultlens.analyzer.kafka;

import static org.assertj.core.api.Assertions.assertThat;

import com.faultlens.common.dto.AnalysisResultDto;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.support.serializer.JacksonJsonDeserializer;
import org.springframework.kafka.support.serializer.JacksonJsonSerializer;

/** The {@code log-analysis} record during a rolling deploy, with the serializers Kafka uses. */
class AnalysisResultMessageTest {
    @Test
    void readsAMessageWithoutTheEnglishFields() {
        String old = "{\"id\":1,\"log_group_id\":2,\"root_cause\":\"Bilinmeyen hata\",\"suggestion\":\"incele\"}";
        try (var deserializer = new JacksonJsonDeserializer<>(AnalysisResultDto.class)) {
            AnalysisResultDto read = deserializer.deserialize("log-analysis", old.getBytes(StandardCharsets.UTF_8));

            assertThat(read.getRootCause()).isEqualTo("Bilinmeyen hata");
            assertThat(read.getRootCauseEn()).isNull();
            assertThat(read.getSuggestionEn()).isNull();
        }
    }

    @Test
    void writesTheEnglishFieldsInSnakeCaseAndReadsThemBack() {
        AnalysisResultDto sent = AnalysisResultDto.builder()
                .rootCauseEn("Unknown error").suggestionEn("Look at the log details.").build();
        try (var serializer = new JacksonJsonSerializer<AnalysisResultDto>();
             var deserializer = new JacksonJsonDeserializer<>(AnalysisResultDto.class)) {
            byte[] record = serializer.serialize("log-analysis", sent);

            assertThat(new String(record, StandardCharsets.UTF_8))
                    .contains("\"root_cause_en\"", "\"suggestion_en\"");
            assertThat(deserializer.deserialize("log-analysis", record)).isEqualTo(sent);
        }
    }
}
