package com.faultlens.analyzer.rule;

import com.faultlens.analyzer.engine.AnalysisResult;
import com.faultlens.common.dto.LogEntryDto;
import com.faultlens.common.text.LocalizedText;
import java.util.Optional;
import org.springframework.stereotype.Component;

@Component
public class NullPointerRule implements AnalysisRule {
    /**
     * Matches NullPointerException traces.
     */
    @Override
    public boolean matches(LogEntryDto entry) {
        return text(entry).contains("NullPointerException");
    }

    /**
     * Explains likely null dereference root cause.
     */
    @Override
    public AnalysisResult analyze(LogEntryDto entry) {
        return new AnalysisResult(
                new LocalizedText(
                        "Null referans erişimi. Nesne initialize edilmemiş veya beklenmedik null değer döndürülmüş.",
                        "Null reference access. The object was not initialized, or an unexpected null value was returned."),
                checkFirstLine(entry),
                null,
                0.9,
                "RULE_BASED",
                getRuleName()
        );
    }

    /**
     * Returns rule priority.
     */
    @Override
    public int getPriority() {
        return 10;
    }

    /**
     * Returns stable rule name.
     */
    @Override
    public String getRuleName() {
        return "NullPointerRule";
    }

    private LocalizedText checkFirstLine(LogEntryDto entry) {
        Optional<String> line = firstApplicationLine(entry);
        return new LocalizedText(
                "Stack trace'deki ilk uygulama satırını kontrol et: " + line.orElse("uygulama satırı bulunamadı"),
                "Check the first application line in the stack trace: " + line.orElse("no application line found"));
    }

    private Optional<String> firstApplicationLine(LogEntryDto entry) {
        String stackTrace = entry.getStackTrace() == null ? entry.getMessage() : entry.getStackTrace();
        return stackTrace == null ? Optional.empty() : stackTrace.lines()
                .map(String::trim)
                .filter(line -> line.startsWith("at ") && 
                                !line.startsWith("at java.") && 
                                !line.startsWith("at javax.") && 
                                !line.startsWith("at sun.") && 
                                !line.startsWith("at org.springframework.") && 
                                !line.startsWith("at org.apache."))
                .findFirst();
    }

    private String text(LogEntryDto entry) {
        return (entry.getStackTrace() == null ? "" : entry.getStackTrace()) + " " + (entry.getMessage() == null ? "" : entry.getMessage());
    }
}
