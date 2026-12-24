package com.faultlens.analyzer.rule;

import com.faultlens.analyzer.engine.AnalysisResult;
import com.faultlens.common.dto.LogEntryDto;
import com.faultlens.common.text.LocalizedText;
import org.springframework.stereotype.Component;

@Component
public class OutOfMemoryRule implements AnalysisRule {
    /**
     * Matches JVM out of memory failures.
     */
    @Override
    public boolean matches(LogEntryDto entry) {
        String text = text(entry);
        return text.contains("OutOfMemoryError") || text.contains("OutOfMemory");
    }

    /**
     * Produces JVM memory guidance.
     */
    @Override
    public AnalysisResult analyze(LogEntryDto entry) {
        return new AnalysisResult(
                new LocalizedText(
                        "JVM heap alanı doldu.",
                        "The JVM heap is full."),
                new LocalizedText(
                        "JVM -Xmx parametresini artır, heap dump al ve memory leak analizi yap.",
                        "Raise the JVM -Xmx setting, take a heap dump and analyze it for memory leaks."),
                null,
                0.95,
                "RULE_BASED",
                getRuleName()
        );
    }

    /**
     * Returns rule priority.
     */
    @Override
    public int getPriority() {
        return 20;
    }

    /**
     * Returns stable rule name.
     */
    @Override
    public String getRuleName() {
        return "OutOfMemoryRule";
    }

    private String text(LogEntryDto entry) {
        return (entry.getStackTrace() == null ? "" : entry.getStackTrace()) + " " + (entry.getMessage() == null ? "" : entry.getMessage());
    }
}
