package com.faultlens.common.text;

/**
 * One text in the two interface languages, produced when it is written so that each reader can pick.
 *
 * @param tr the Turkish text, always there
 * @param en the English text; null where only Turkish exists (answers of the AI engine, old rows)
 */
public record LocalizedText(String tr, String en) {
    /** Both languages of a format string; they get the same arguments ({@code %2$s} reorders them). */
    public static LocalizedText format(String tr, String en, Object... args) {
        return new LocalizedText(tr.formatted(args), en.formatted(args));
    }

    /** The English text, or the Turkish one when there is none. */
    public String english() {
        return en != null ? en : tr;
    }

    /** The text for a language ({@code "tr"}/{@code "en"}); Turkish for anything else or null. */
    public String in(String language) {
        return "en".equalsIgnoreCase(language) ? english() : tr;
    }
}
