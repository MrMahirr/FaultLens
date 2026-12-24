package com.faultlens.api.alarm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.google.re2j.PatternSyntaxException;
import java.time.Duration;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Which user patterns are small enough for the shared consumer (P11 / 23). */
class AlarmPatternsTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}",
            "\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}:\\d{2}\\.\\d{3} \\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}",
            "\\{1000\\}\\{1000\\}\\{1000\\}",
            "[{1000}]x{3}[]{2000}]",
            "\\Qa{1000}{1000}\\E",
            "(?i)timeout after (\\d{1,6})ms",
            "a{,1000}{x}",
            "\\x{2028}|\\x{2029}|\\x{20000}",
            "(?i)[a-z\u4e00-\u9fa5]"
    })
    void acceptsOrdinaryPatterns(String regex) {
        assertThat(AlarmPatterns.compile(regex)).isNotNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "((a{1000}){1000}){1000}",
            "(?:(?:(?:a{900}){900}){900}){900}",
            "((((){1000}){1000}){1000}){1000}",
            "((\\Qabc\\E{1000}){1000}){1000}",
            "(([a-z]{1000,}){1000,}){1000}",
            "(?:a?){1000}!",
            "(a{100}){100}",
            "a{99}(?i){99}(?i){99}(?i){99}",
            "a{99}\\Q\\E{99}\\Q\\E{99}\\Q\\E{99}",
            "{007}{999}(?i){999}(?i){999}"
    })
    void refusesPatternsThatGrowTooLarge(String regex) {
        assertThatThrownBy(() -> AlarmPatterns.compile(regex))
                .isInstanceOf(PatternSyntaxException.class).hasMessageContaining("too complex");
    }

    @ParameterizedTest
    @ValueSource(strings = {"[a-z&&[^b]]", "[^\\]&&a]"})
    void refusesClassIntersections(String regex) {
        assertThatThrownBy(() -> AlarmPatterns.compile(regex))
                .isInstanceOf(PatternSyntaxException.class).hasMessageContaining("&&");
    }

    /** RE2/J 1.8 looped for ever on U+1C80 to U+1C88 when ignoring case. */
    @ParameterizedTest
    @ValueSource(strings = {"(?i)\u1c80", "(?i)\\x{1C88}", "(?i)[\\x{80}-\\x{FFFF}]", "(?i)[b-\\x{10FFFF}]"})
    void compilesOldCyrillicLettersIgnoringCase(String regex) {
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> AlarmPatterns.compile(regex));
    }
}
