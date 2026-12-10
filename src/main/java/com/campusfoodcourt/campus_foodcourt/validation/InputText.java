package com.campusfoodcourt.campus_foodcourt.validation;

/**
 * Normalisation of free-text request fields, applied <b>before</b> bean validation (in the request records' compact
 * constructors), so that validation, the services and the database all judge the same value.
 * <p>
 * Without it the three layers disagree about whitespace: {@code @NotBlank} only trims characters up to U+0020,
 * {@link String#strip()} removes {@link Character#isWhitespace} characters, and the database CHECKs use
 * {@code [:space:]}. A value consisting of an ideographic space (U+3000) then passed validation but became empty in
 * the service, which failed with a server error instead of a 400.
 */
public final class InputText {

    private InputText() {
    }

    /**
     * Removes leading and trailing Unicode whitespace; {@code null} stays {@code null}. Removed are all characters with
     * the Unicode {@code White_Space} property (including no-break spaces such as U+00A0 and U+202F, U+0085 and the
     * ideographic space U+3000) and everything {@link Character#isWhitespace} reports. Inner whitespace is kept.
     * <p>
     * A non-empty result is never changed again by {@link String#strip()} and is never {@link String#isBlank()}, so the
     * services and entities see exactly the validated value. It can still begin or end with ASCII control characters
     * (U+0000 to U+0008, U+000E to U+001B), which are not whitespace and are kept here, but which {@link String#trim()}
     * removes. {@code @NotBlank} judges the value after {@code trim()}, so it rejects a value consisting only of such
     * characters, which is a 400 rather than a server error.
     */
    public static String strip(String value) {
        if (value == null) {
            return null;
        }
        int start = 0;
        int end = value.length();
        while (start < end) {
            int cp = value.codePointAt(start);
            if (!isWhitespace(cp)) {
                break;
            }
            start += Character.charCount(cp);
        }
        while (end > start) {
            int cp = value.codePointBefore(end);
            if (!isWhitespace(cp)) {
                break;
            }
            end -= Character.charCount(cp);
        }
        return value.substring(start, end);
    }

    /** Unicode White_Space, plus the separators U+001C..U+001F that {@link Character#isWhitespace} also reports. */
    static boolean isWhitespace(int codePoint) {
        return Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint) || codePoint == 0x0085;
    }
}
