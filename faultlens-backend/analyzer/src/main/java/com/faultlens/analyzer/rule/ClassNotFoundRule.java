package com.faultlens.analyzer.rule;

import com.faultlens.analyzer.engine.AnalysisResult;
import com.faultlens.common.dto.LogEntryDto;
import com.faultlens.common.text.LocalizedText;
import org.springframework.stereotype.Component;

@Component
public class ClassNotFoundRule implements AnalysisRule {
    /**
     * Matches classpath failures.
     */
    @Override
    public boolean matches(LogEntryDto entry) {
        String text = text(entry);
        return text.contains("ClassNotFoundException") || text.contains("NoClassDefFoundError");
    }

    /**
     * Produces dependency guidance.
     */
    @Override
    public AnalysisResult analyze(LogEntryDto entry) {
        return new AnalysisResult(
                new LocalizedText(
                        "Eksik bağımlılık veya classpath sorunu.",
                        "A dependency is missing, or the classpath is wrong."),
                new LocalizedText(
                        "pom.xml / build.gradle bağımlılıklarını ve deployment artifact'ini kontrol et.",
                        "Check the dependencies in pom.xml / build.gradle and the deployment artifact."),
                null,
                0.90,
                "RULE_BASED",
                getRuleName()
        );
    }

    /**
     * Returns rule priority.
     */
    @Override
    public int getPriority() {
        return 35;
    }

    /**
     * Returns stable rule name.
     */
    @Override
    public String getRuleName() {
        return "ClassNotFoundRule";
    }

    private String text(LogEntryDto entry) {
        return (entry.getStackTrace() == null ? "" : entry.getStackTrace()) + " " + (entry.getMessage() == null ? "" : entry.getMessage());
    }
}
