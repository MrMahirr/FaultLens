package com.faultlens.api.alarm;

import com.faultlens.common.exception.FaultLensException;
import com.google.re2j.Pattern;
import com.google.re2j.PatternSyntaxException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.Optional;

/**
 * Compiles and validates user-supplied {@code PATTERN} alarm rule regular expressions using RE2/J
 * for linear-time matching (P11 / 23). Both save-time validation and evaluation-time compilation
 * go through {@link #compile(String)} with the same flags and complexity limits.
 */
public final class AlarmPatterns {
    /** Maximum number of characters evaluated against a PATTERN rule per log entry. */
    public static final int MAX_EVALUATED_CHARS = 65_536;
    /**
     * Maximum estimated size before a regex is handed to RE2/J, which writes counted repeats out while
     * compiling. Only keeps nested repeats from filling the heap; {@link #MAX_PROGRAM_SIZE} decides.
     */
    static final long MAX_ESTIMATED_SIZE = 10_000;
    /** Maximum compiled RE2/J program instruction count allowed for a PATTERN rule. */
    public static final int MAX_PROGRAM_SIZE = 1_000;
    private static final int COMPILE_FLAGS = 0;
    private static final String TOO_COMPLEX_PREFIX = "too complex";

    private AlarmPatterns() {
    }

    /**
     * Compiles a pattern with the single shared RE2/J configuration, rejecting unsafe repeat
     * expansions, unsupported {@code &&} class intersections, and oversized compiled programs.
     */
    public static Pattern compile(String regex) {
        validateBeforeCompile(regex);
        Pattern compiled = Pattern.compile(regex, COMPILE_FLAGS);
        int programSize = compiled.programSize();
        if (programSize > MAX_PROGRAM_SIZE) {
            throw new PatternSyntaxException(
                    TOO_COMPLEX_PREFIX + " (compiled size " + programSize + " exceeds limit of " + MAX_PROGRAM_SIZE + ")",
                    regex);
        }
        return compiled;
    }

    /**
     * Validates a user-supplied pattern before saving, refusing syntax errors, overly complex
     * patterns, and Java/PCRE constructs RE2 does not support.
     */
    public static Pattern compileForSave(String regex) {
        if (regex == null || regex.isBlank()) {
            throw new FaultLensException("PATTERN rules need a pattern", "INVALID_ALARM_RULE");
        }
        try {
            return compile(regex);
        } catch (PatternSyntaxException ex) {
            String detail = ex.getDescription();
            if (detail != null && detail.startsWith(TOO_COMPLEX_PREFIX)) {
                throw new FaultLensException("Invalid pattern: " + detail, "INVALID_ALARM_RULE", ex);
            }
            if (isUnsupportedRe2Syntax(regex, ex)) {
                throw new FaultLensException(
                        "Invalid pattern: uses syntax that is not supported (for example lookaround, backreferences, possessive quantifiers): "
                                + detail,
                        "INVALID_ALARM_RULE",
                        ex);
            }
            throw new FaultLensException("Invalid pattern: " + detail, "INVALID_ALARM_RULE", ex);
        }
    }

    /** Attempts to compile a persisted pattern; returns empty when RE2 cannot compile it. */
    public static Optional<Pattern> tryCompile(String regex) {
        if (regex == null || regex.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(compile(regex));
        } catch (PatternSyntaxException ex) {
            return Optional.empty();
        }
    }

    /**
     * Refuses class intersections and patterns whose written-out repeats would be too large. Repeats
     * multiply only what they repeat: siblings such as the parts of a UUID add up.
     */
    private static void validateBeforeCompile(String regex) {
        if (regex == null) {
            throw new PatternSyntaxException("pattern must not be null", "");
        }
        int len = regex.length();
        Deque<Long> enclosing = new ArrayDeque<>();
        long size = 0L; // of the group being read, without its last atom
        long atom = 0L; // the last atom: what a following repeat applies to
        int i = 0;
        while (i < len) {
            char c = regex.charAt(i);
            RepeatToken repeat = c == '{' ? parseCountedRepeat(regex, i) : null;
            int nothingEnd = nothingEnd(regex, i);
            if (repeat != null) {
                atom = Math.max(1L, atom) * repeat.count();
                i = repeat.nextIndex();
            } else if (nothingEnd > 0) {
                i = nothingEnd; // a repeat after it applies to the atom before it
            } else if (c == '(') {
                enclosing.push(size + atom);
                size = 0L;
                atom = 0L;
                i++;
            } else if (c == ')' && !enclosing.isEmpty()) {
                atom += size + 2L; // a capturing group has two instructions of its own
                size = enclosing.pop();
                i++;
            } else if (c == '*' || c == '+' || c == '?') {
                atom++;
                i++;
            } else {
                size += atom;
                atom = 1L;
                if (regex.startsWith("\\Q", i)) {
                    int end = regex.indexOf("\\E", i + 2);
                    size += (end < 0 ? len : end) - (i + 2L);
                    i = end < 0 ? len : end + 2;
                } else if (c == '\\') {
                    i = escapeEnd(regex, i);
                } else if (c == '[') {
                    i = classEnd(regex, i);
                } else {
                    i++;
                }
            }
            if (size + atom > MAX_ESTIMATED_SIZE) {
                throw new PatternSyntaxException(
                        TOO_COMPLEX_PREFIX + " (its counted repeats are too large when written out)", regex);
            }
        }
    }

    /** The index after a flag group such as {@code (?i)} or an empty quote, which match nothing; else -1. */
    private static int nothingEnd(String regex, int start) {
        if (regex.startsWith("\\Q\\E", start)) {
            return start + 4;
        }
        if (!regex.startsWith("(?", start)) {
            return -1;
        }
        int i = start + 2;
        while (i < regex.length() && "imsU-".indexOf(regex.charAt(i)) >= 0) {
            i++;
        }
        return i < regex.length() && regex.charAt(i) == ')' ? i + 1 : -1;
    }

    /** The index after the escape at {@code start}; the braces of {@code \\x{2028}} are no repeat. */
    private static int escapeEnd(String regex, int start) {
        int brace = regex.startsWith("\\x{", start) ? regex.indexOf('}', start) : -1;
        return brace > 0 ? brace + 1 : Math.min(start + 2, regex.length());
    }

    /** The index after the character class that opens at {@code start}; refuses {@code &&} in it. */
    private static int classEnd(String regex, int start) {
        int len = regex.length();
        int i = start + 1;
        if (i < len && regex.charAt(i) == '^') {
            i++;
        }
        if (i < len && regex.charAt(i) == ']') {
            i++; // a literal bracket in first place
        }
        while (i < len) {
            char c = regex.charAt(i);
            if (c == ']') {
                return i + 1;
            }
            if (regex.startsWith("&&", i)) {
                throw new PatternSyntaxException("character class intersection '&&' is not supported", regex);
            }
            int posixEnd = regex.startsWith("[:", i) ? posixClassEnd(regex, i) : -1;
            i = posixEnd > 0 ? posixEnd : c == '\\' ? Math.min(i + 2, len) : i + 1;
        }
        return len;
    }

    private static int posixClassEnd(String regex, int start) {
        int len = regex.length();
        int p = start + 2;
        if (p < len && regex.charAt(p) == '^') {
            p++;
        }
        int nameStart = p;
        while (p < len) {
            char ch = regex.charAt(p);
            if ((ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9')) {
                p++;
            } else {
                break;
            }
        }
        if (p > nameStart && p + 1 < len && regex.charAt(p) == ':' && regex.charAt(p + 1) == ']') {
            return p + 2;
        }
        return -1;
    }

    private static RepeatToken parseCountedRepeat(String regex, int openBrace) {
        int len = regex.length();
        int p = openBrace + 1;
        if (p >= len || !startsCount(regex, p)) {
            return null;
        }
        long first = 0L;
        while (p < len && isAsciiDigit(regex.charAt(p))) {
            if (first <= MAX_ESTIMATED_SIZE) {
                first = first * 10L + (regex.charAt(p) - '0');
            }
            p++;
        }
        if (p >= len) {
            return null;
        }
        char sep = regex.charAt(p);
        if (sep == '}') {
            return new RepeatToken(Math.max(1L, first), p + 1);
        }
        if (sep != ',') {
            return null;
        }
        p++;
        if (p >= len) {
            return null;
        }
        if (regex.charAt(p) == '}') {
            return new RepeatToken(Math.max(1L, first), p + 1);
        }
        if (!startsCount(regex, p)) {
            return null;
        }
        long second = 0L;
        while (p < len && isAsciiDigit(regex.charAt(p))) {
            if (second <= MAX_ESTIMATED_SIZE) {
                second = second * 10L + (regex.charAt(p) - '0');
            }
            p++;
        }
        if (p < len && regex.charAt(p) == '}') {
            return new RepeatToken(Math.max(1L, Math.max(first, second)), p + 1);
        }
        return null;
    }

    /** RE2 reads a count with a leading zero as literal text. */
    private static boolean startsCount(String regex, int i) {
        return isAsciiDigit(regex.charAt(i))
                && (regex.charAt(i) != '0' || i + 1 >= regex.length() || !isAsciiDigit(regex.charAt(i + 1)));
    }

    private static boolean isAsciiDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isUnsupportedRe2Syntax(String regex, PatternSyntaxException ex) {
        String description = ex.getDescription();
        if (description != null) {
            String lower = description.toLowerCase(Locale.ROOT);
            if (lower.contains("unsupported") || lower.contains("not supported")) {
                return true;
            }
        }
        try {
            java.util.regex.Pattern.compile(regex);
            return true;
        } catch (java.util.regex.PatternSyntaxException | StackOverflowError ignored) {
            return false;
        }
    }

    private record RepeatToken(long count, int nextIndex) {
    }
}
