package io.effective.retrieval.core.runtime.impact.multi;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.regex.Pattern;

/** Opaque positions for explicit sets and diff seeds. Legacy multi tokens can only request a restart. */
public final class OriginCursor {
    private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern MULTI = Pattern.compile("o2[|]([0-9a-f]{64})[|]([1-9][0-9]{0,9})");
    private static final Pattern LEGACY = Pattern.compile("o1[|][0-9a-f]{16}[|][1-9][0-9]{0,8}");
    private static final Pattern SINGLE = Pattern.compile("[0-9]{1,9}");
    private static final Decoded INVALID = new Decoded(0, false, true);
    private static final Decoded MISMATCH = new Decoded(0, true, false);

    public record Decoded(int offset, boolean mismatch, boolean invalid) {}

    private OriginCursor() {}

    public static boolean validFingerprint(String value) {
        return value != null && DIGEST.matcher(value).matches();
    }

    public static String encode(String fingerprint, int offset) {
        if (offset <= 0 || !validFingerprint(fingerprint)) throw new IllegalArgumentException("Invalid impact position");
        return Base64.getEncoder().encodeToString(("o2|" + fingerprint + "|" + offset)
                .getBytes(StandardCharsets.US_ASCII));
    }

    public static Decoded decode(String cursor, String fingerprint) {
        return decode(cursor, fingerprint, Long.MAX_VALUE);
    }

    /** Compare scope before offset bounds. A smaller new result is still a change of scope. */
    public static Decoded decode(String cursor, String fingerprint, long total) {
        if (cursor == null || cursor.isBlank()) return new Decoded(0, false, false);
        String text = text(cursor);
        if (LEGACY.matcher(text).matches() || SINGLE.matcher(text).matches()) return MISMATCH;
        var match = MULTI.matcher(text);
        if (!match.matches()) return INVALID;
        long offset = Long.parseLong(match.group(2));
        if (offset > Integer.MAX_VALUE) return INVALID;
        if (!match.group(1).equals(fingerprint)) return MISMATCH;
        return offset >= total ? INVALID : new Decoded((int) offset, false, false);
    }

    public static boolean isMultiCursor(String cursor) {
        String value = text(cursor);
        var match = MULTI.matcher(value);
        return LEGACY.matcher(value).matches()
                || match.matches() && Long.parseLong(match.group(2)) <= Integer.MAX_VALUE;
    }

    private static String text(String cursor) {
        if (cursor == null || cursor.length() > 128) return "";
        try {
            byte[] bytes = Base64.getDecoder().decode(cursor);
            if (!Base64.getEncoder().encodeToString(bytes).equals(cursor)) return "";
            return new String(bytes, StandardCharsets.US_ASCII);
        } catch (IllegalArgumentException ex) {
            return "";
        }
    }
}
