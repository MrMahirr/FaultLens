package com.faultlens.analyzer.engine;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.faultlens.common.dto.LogEntryDto;
import com.faultlens.common.text.LocalizedText;
import com.faultlens.processor.model.LogGroup;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class AiAnalysisEngine implements AnalysisEngine {
    private static final LocalizedText READ_THE_LOG =
            new LocalizedText("Log detaylarını incele.", "Look at the log details.");

    /** Deployment-level switch (AI_ENABLED); the per-system choice is EnginePreference. */
    private final boolean enabled;
    private final String apiKey;
    private final String model;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public AiAnalysisEngine(
            @Value("${faultlens.analyzer.ai.enabled:false}") boolean enabled,
            @Value("${faultlens.analyzer.ai.openai-api-key:}") String apiKey,
            @Value("${faultlens.analyzer.ai.model:gpt-4o-mini}") String model,
            ObjectMapper objectMapper) {
        this.enabled = enabled;
        this.apiKey = apiKey;
        this.model = model;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    /**
     * Sends the log context to OpenAI and parses a JSON analysis response.
     */
    @Override
    public AnalysisResult analyze(LogEntryDto entry, LogGroup group) {
        if (!isAvailable()) {
            return AnalysisResult.unknown();
        }
        try {
            String body = objectMapper.writeValueAsString(Map.of(
                    "model", model,
                    "temperature", 0.1,
                    "messages", List.of(
                            Map.of("role", "system", "content", systemPrompt()),
                            Map.of("role", "user", "content", userPrompt(entry, group))
                    )));
            HttpRequest request = HttpRequest.newBuilder(URI.create("https://api.openai.com/v1/chat/completions"))
                    .timeout(Duration.ofSeconds(10))
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                return parseResponse(response.body());
            }
            log.warn("AI analysis failed with status {}", response.statusCode());
        } catch (Exception ex) {
            log.warn("AI analysis request failed", ex);
        }
        return AnalysisResult.unknown();
    }

    /**
     * Returns whether AI analysis is configured.
     */
    @Override
    public boolean isAvailable() {
        return enabled && apiKey != null && !apiKey.isBlank();
    }

    private AnalysisResult parseResponse(String responseBody) throws Exception {
        JsonNode root = objectMapper.readTree(responseBody);
        countTokens(root.path("usage"));
        String content = root.path("choices").path(0).path("message").path("content").asText("{}");
        JsonNode result = objectMapper.readTree(stripJsonFence(content));
        return new AnalysisResult(
                answerOr(result, "rootCause", AnalysisResult.UNKNOWN_ROOT_CAUSE),
                answerOr(result, "suggestion", READ_THE_LOG),
                null,
                result.path("confidenceScore").asDouble(0.1),
                "AI",
                "AiAnalysisEngine"
        );
    }

    /** The model's own words exist only in the language it answered in; a missing field gets our text. */
    private static LocalizedText answerOr(JsonNode result, String field, LocalizedText fallback) {
        return result.path(field).asStringOpt().map(text -> new LocalizedText(text, null)).orElse(fallback);
    }

    /** {@code faultlens_ai_tokens_total{type,model}} (P08) from the OpenAI usage block. */
    private void countTokens(JsonNode usage) {
        for (String type : List.of("prompt", "completion")) {
            long tokens = usage.path(type + "_tokens").asLong(0);
            if (tokens > 0) {
                io.micrometer.core.instrument.Metrics.counter("faultlens.ai.tokens", "type", type, "model", model)
                        .increment(tokens);
            }
        }
    }

    private String stripJsonFence(String content) {
        String trimmed = content == null ? "{}" : content.trim();
        if (trimmed.startsWith("```")) {
            trimmed = trimmed.replaceFirst("^```(?:json)?", "").replaceFirst("```$", "").trim();
        }
        return trimmed;
    }

    private String systemPrompt() {
        return "Sen bir backend sistem uzmanısın. Verilen Java/sistem log hatasının kök nedenini ve çözüm önerisini JSON formatında döndür: {rootCause, suggestion, confidenceScore}";
    }

    private String userPrompt(LogEntryDto entry, LogGroup group) {
        String message = entry.getMessage() == null ? "" : entry.getMessage();
        String stackTrace = entry.getStackTrace() == null ? "" : entry.getStackTrace();
        String groupMessage = group == null || group.getFirstMessage() == null ? "" : group.getFirstMessage();
        String prompt = "message:\n%s\n\nstackTrace:\n%s\n\ngroupFirstMessage:\n%s".formatted(message, stackTrace, groupMessage);
        return prompt.substring(0, Math.min(prompt.length(), 6000));
    }
}
