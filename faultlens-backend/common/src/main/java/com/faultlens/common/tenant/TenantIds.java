package com.faultlens.common.tenant;

import java.util.OptionalLong;
import java.util.regex.Pattern;

/** Reads ids that arrive as text from outside (header, query parameter, channel name). */
public final class TenantIds {
    // Plain ASCII decimals only: Long.parseLong also takes "+5", "-5" and digits of other scripts,
    // which would give one project several spellings.
    private static final Pattern POSITIVE = Pattern.compile("[1-9][0-9]{0,18}");

    private TenantIds() {
    }

    /** The id, or empty for anything that is not a positive number in the bigint range. */
    public static OptionalLong parse(String value) {
        if (value == null || !POSITIVE.matcher(value).matches()) {
            return OptionalLong.empty();
        }
        try {
            return OptionalLong.of(Long.parseLong(value));
        } catch (NumberFormatException tooLarge) {
            return OptionalLong.empty();
        }
    }
}
