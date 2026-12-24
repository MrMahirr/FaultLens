package com.faultlens.analyzer.engine;

import com.faultlens.common.text.LocalizedText;

public record AnalysisResult(
        LocalizedText rootCause,
        LocalizedText suggestion,
        String affectedDeployment,
        Double confidenceScore,
        String engineType,
        String matchedRule
) {
    static final LocalizedText UNKNOWN_ROOT_CAUSE = new LocalizedText("Bilinmeyen hata", "Unknown error");

    /** A result in Turkish only, as a model answers. */
    public AnalysisResult(String rootCause, String suggestion, String affectedDeployment, Double confidenceScore, String engineType) {
        this(new LocalizedText(rootCause, null), new LocalizedText(suggestion, null),
                affectedDeployment, confidenceScore, engineType, null);
    }

    /**
     * Creates an unknown-cause result.
     */
    public static AnalysisResult unknown() {
        return new AnalysisResult(
                UNKNOWN_ROOT_CAUSE,
                new LocalizedText(
                        "Log detaylarını, son deployment kayıtlarını ve bağımlı servis durumlarını birlikte incele.",
                        "Look at the log details, recent deployments and dependent services together."),
                null,
                0.1,
                "RULE_BASED",
                null
        );
    }

    /**
     * Returns a copy with adjusted deployment and confidence values.
     */
    public AnalysisResult withCorrelation(String deployment, double confidence) {
        return new AnalysisResult(rootCause, suggestion, deployment, confidence, engineType, matchedRule);
    }
}
