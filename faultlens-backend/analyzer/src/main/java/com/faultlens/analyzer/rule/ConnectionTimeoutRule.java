package com.faultlens.analyzer.rule;

import com.faultlens.analyzer.engine.AnalysisResult;
import com.faultlens.common.dto.LogEntryDto;
import com.faultlens.common.text.LocalizedText;
import org.springframework.stereotype.Component;

@Component
public class ConnectionTimeoutRule implements AnalysisRule {
    /**
     * Matches network and socket timeout failures.
     */
    @Override
    public boolean matches(LogEntryDto entry) {
        String text = text(entry);
        return text.contains("Connection refused")
                || text.contains("Connection timed out")
                || text.contains("SocketTimeoutException")
                || text.contains("ConnectException");
    }

    /**
     * Produces dependency reachability guidance.
     */
    @Override
    public AnalysisResult analyze(LogEntryDto entry) {
        return new AnalysisResult(
                new LocalizedText(
                        "Bağımlı servis veya veritabanına ulaşılamıyor.",
                        "A dependent service or the database cannot be reached."),
                new LocalizedText(
                        "Network policy, servis health durumu ve firewall kurallarını kontrol et.",
                        "Check the network policy, the health of the service and the firewall rules."),
                null,
                0.85,
                "RULE_BASED",
                getRuleName()
        );
    }

    /**
     * Returns rule priority.
     */
    @Override
    public int getPriority() {
        return 30;
    }

    /**
     * Returns stable rule name.
     */
    @Override
    public String getRuleName() {
        return "ConnectionTimeoutRule";
    }

    private String text(LogEntryDto entry) {
        return (entry.getStackTrace() == null ? "" : entry.getStackTrace()) + " " + (entry.getMessage() == null ? "" : entry.getMessage());
    }
}
