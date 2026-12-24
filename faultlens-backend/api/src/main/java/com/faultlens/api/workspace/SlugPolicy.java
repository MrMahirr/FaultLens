package com.faultlens.api.workspace;

import com.faultlens.common.exception.FaultLensException;
import java.text.Normalizer;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * What a workspace or project slug may look like (P11 / 11), and how a free one is found. The same
 * rule is in the database (V27 CHECK) and in the frontend (features/workspaces/lib/slug.ts).
 */
public final class SlugPolicy {
    public static final int MAX_LENGTH = 40;
    public static final String PATTERN = "^[a-z0-9][a-z0-9-]{2,39}$";
    /** First path segments of the application: no workspace or project may be called like them. */
    public static final Set<String> RESERVED = Set.of("api", "w", "login", "register", "platform", "account", "invite");

    private static final Pattern VALID = Pattern.compile(PATTERN);
    private static final Pattern DIACRITICS = Pattern.compile("\\p{M}+");
    private static final Pattern NOT_SLUG = Pattern.compile("[^a-z0-9]+");
    private static final int MAX_SUGGESTION = 1000;

    private SlugPolicy() {
    }

    /** True for a slug that is well formed and not reserved. */
    public static boolean isUsable(String slug) {
        return slug != null && VALID.matcher(slug).matches() && !RESERVED.contains(slug);
    }

    /** The slug itself, or {@code INVALID_SLUG} / {@code RESERVED_SLUG}. */
    public static String requireUsable(String slug) {
        if (slug == null || !VALID.matcher(slug).matches()) {
            throw new FaultLensException(
                    "A slug has 3-40 lowercase letters, digits or hyphens and starts with a letter or digit",
                    "INVALID_SLUG");
        }
        if (RESERVED.contains(slug)) {
            throw new FaultLensException("\"" + slug + "\" is reserved for the application", "RESERVED_SLUG");
        }
        return slug;
    }

    /** A slug from a display name ("Ödeme Servisi" becomes "odeme-servisi"); may still be too short. */
    public static String fromName(String name) {
        String plain = DIACRITICS.matcher(Normalizer.normalize(name.replace('ı', 'i').replace('İ', 'I'),
                Normalizer.Form.NFD)).replaceAll("");
        String slug = NOT_SLUG.matcher(plain.toLowerCase(Locale.ROOT)).replaceAll("-");
        slug = trimHyphens(slug.length() > MAX_LENGTH ? slug.substring(0, MAX_LENGTH) : slug);
        return slug;
    }

    /**
     * The slug to use for a new workspace or project: the requested one, or one made from the name.
     * Fails with {@code INVALID_SLUG}, {@code RESERVED_SLUG}, or {@code SLUG_TAKEN} with the next free slug.
     */
    public static String claim(String requested, String name, Predicate<String> taken) {
        String slug = requested == null || requested.isBlank() ? fromName(name) : requested.trim();
        requireUsable(slug);
        if (taken.test(slug)) {
            throw new SlugTakenException(slug, suggest(slug, taken));
        }
        return slug;
    }

    /** The first of {@code slug-2}, {@code slug-3}, … that is usable and not taken. */
    public static String suggest(String slug, Predicate<String> taken) {
        for (int n = 2; n <= MAX_SUGGESTION; n++) {
            String suffix = "-" + n;
            String base = slug.length() + suffix.length() > MAX_LENGTH
                    ? trimHyphens(slug.substring(0, MAX_LENGTH - suffix.length())) : slug;
            String candidate = base + suffix;
            if (isUsable(candidate) && !taken.test(candidate)) {
                return candidate;
            }
        }
        throw new FaultLensException("No free slug found for \"" + slug + "\"", "SLUG_TAKEN");
    }

    private static String trimHyphens(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && value.charAt(start) == '-') {
            start++;
        }
        while (end > start && value.charAt(end - 1) == '-') {
            end--;
        }
        return value.substring(start, end);
    }
}
