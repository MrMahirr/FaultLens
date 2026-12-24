package com.faultlens.analyzer.rule;

import com.faultlens.analyzer.engine.AnalysisResult;
import com.faultlens.common.dto.LogEntryDto;
import com.faultlens.common.text.LocalizedText;
import org.springframework.stereotype.Component;

@Component
public class StackOverflowRule implements AnalysisRule {
    /**
     * Matches stack overflow errors.
     */
    @Override
    public boolean matches(LogEntryDto entry) {
        return text(entry).contains("StackOverflowError");
    }

    /**
     * Produces recursion guidance.
     */
    @Override
    public AnalysisResult analyze(LogEntryDto entry) {
        return new AnalysisResult(
                new LocalizedText(
                        "Sonsuz recursive çağrı.",
                        "Endless recursive call."),
                new LocalizedText(
                        "Stack trace'deki tekrar eden method çağrılarını incele, base case ekle.",
                        "Look at the repeating method calls in the stack trace and add a base case."),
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
        return 15;
    }

    /**
     * Returns stable rule name.
     */
    @Override
    public String getRuleName() {
        return "StackOverflowRule";
    }

    private String text(LogEntryDto entry) {
        return (entry.getStackTrace() == null ? "" : entry.getStackTrace()) + " " + (entry.getMessage() == null ? "" : entry.getMessage());
    }
}
