package com.faultlens.analyzer.engine;

import static org.assertj.core.api.Assertions.assertThat;

import com.faultlens.common.text.LocalizedText;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class AiAnalysisEngineTest {
    @Test
    void keepsTheModelsAnswerInTurkishOnlyAndFillsGapsInBothLanguages() {
        AiAnalysisEngine engine = new AiAnalysisEngine(true, "test-key", "gpt-4o-mini", new ObjectMapper());

        AnalysisResult answered = parse(engine, "{\\\"rootCause\\\":\\\"Bağlantı koptu\\\",\\\"suggestion\\\":\\\"Yeniden dene\\\"}");
        AnalysisResult empty = parse(engine, "{}");

        assertThat(answered.rootCause()).isEqualTo(new LocalizedText("Bağlantı koptu", null));
        assertThat(answered.suggestion()).isEqualTo(new LocalizedText("Yeniden dene", null));
        assertThat(empty.rootCause()).isEqualTo(new LocalizedText("Bilinmeyen hata", "Unknown error"));
        assertThat(empty.suggestion())
                .isEqualTo(new LocalizedText("Log detaylarını incele.", "Look at the log details."));
    }

    @Test
    void aListOrObjectAnswerFallsBackForThatFieldOnlyAndKeepsTheRest() {
        AiAnalysisEngine engine = new AiAnalysisEngine(true, "test-key", "gpt-4o-mini", new ObjectMapper());

        AnalysisResult listed = parse(engine, "{\\\"rootCause\\\":\\\"Pool exhausted\\\","
                + "\\\"suggestion\\\":[\\\"Raise the pool\\\"],\\\"confidenceScore\\\":0.95}");
        AnalysisResult nested = parse(engine, "{\\\"rootCause\\\":{\\\"text\\\":\\\"Pool\\\"},"
                + "\\\"suggestion\\\":\\\"Raise the pool\\\",\\\"confidenceScore\\\":0.95}");

        assertThat(listed.rootCause()).isEqualTo(new LocalizedText("Pool exhausted", null));
        assertThat(listed.suggestion()).isEqualTo(new LocalizedText("Log detaylarını incele.", "Look at the log details."));
        assertThat(listed.confidenceScore()).isEqualTo(0.95);
        assertThat(nested.rootCause()).isEqualTo(AnalysisResult.UNKNOWN_ROOT_CAUSE);
        assertThat(nested.suggestion()).isEqualTo(new LocalizedText("Raise the pool", null));
        assertThat(nested.confidenceScore()).isEqualTo(0.95);
    }

    /** {@code content}: the model's answer, escaped as the string it is inside the API response. */
    private static AnalysisResult parse(AiAnalysisEngine engine, String content) {
        return ReflectionTestUtils.invokeMethod(engine, "parseResponse",
                "{\"choices\":[{\"message\":{\"content\":\"" + content + "\"}}]}");
    }

    @Test
    void unavailableWithoutApiKey() {
        AiAnalysisEngine engine = new AiAnalysisEngine(true, "", "gpt-4o-mini", new ObjectMapper());

        assertThat(engine.isAvailable()).isFalse();
    }

    @Test
    void availableWithApiKey() {
        AiAnalysisEngine engine = new AiAnalysisEngine(true, "test-key", "gpt-4o-mini", new ObjectMapper());

        assertThat(engine.isAvailable()).isTrue();
    }

    @Test
    void unavailableWhenSwitchedOffEvenWithApiKey() {
        // AI_ENABLED=false is the deployment-level kill switch (cost, data leaving the system).
        AiAnalysisEngine engine = new AiAnalysisEngine(false, "test-key", "gpt-4o-mini", new ObjectMapper());

        assertThat(engine.isAvailable()).isFalse();
    }
}
