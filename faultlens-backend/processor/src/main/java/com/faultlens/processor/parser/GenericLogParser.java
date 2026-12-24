package com.faultlens.processor.parser;

import com.faultlens.common.dto.LogEventDto;
import com.faultlens.common.enums.Severity;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

@Component
public class GenericLogParser implements LogParser {
    private static final Pattern CRITICAL_WORD = wordPattern("CRITICAL|FATAL");
    private static final Pattern ERROR_WORD = wordPattern("ERROR");
    private static final Pattern WARN_WORD = wordPattern("WARN|WARNING");
    private static final Pattern DEBUG_WORD = wordPattern("DEBUG");

    /**
     * Generic parser supports every event.
     */
    @Override
    public boolean supports(LogEventDto event) {
        return true;
    }

    /**
     * Classifies logs by common severity keywords.
     */
    @Override
    public ParsedLog parse(LogEventDto event) {
        String text = event.getRawLine() != null ? event.getRawLine() : event.getMessage();
        String sample = LogTextLimit.prefixForParse(text);
        String upper = sample == null ? "" : sample.toUpperCase(Locale.ROOT);
        // Whole words only: "errorCount=0" or "warning-free" must not raise the level.
        Severity severity = CRITICAL_WORD.matcher(upper).find() ? Severity.CRITICAL
                : ERROR_WORD.matcher(upper).find() ? Severity.ERROR
                : WARN_WORD.matcher(upper).find() ? Severity.WARN
                : DEBUG_WORD.matcher(upper).find() ? Severity.DEBUG
                : Severity.INFO;
        return new ParsedLog(text, null, severity, Map.of("format", "generic"));
    }

    private static Pattern wordPattern(String alternatives) {
        return Pattern.compile("(?<![A-Z0-9_])(?:" + alternatives + ")(?![A-Z0-9_])");
    }

    /**
     * Generic parser is the fallback parser.
     */
    @Override
    public int getPriority() {
        return 999;
    }
}
