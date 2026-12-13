package io.effective.retrieval.core.runtime.impact.multi;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Feature 531 (FR-016, plan D7): the page cursor of a multi-origin or diff-seeded {@code impact}:
 * {@code base64("o1|" + fingerprint + "|" + offset)}. It binds the resolved origin set by a fingerprint, so replaying
 * it against a different set is detected, never silently paged. The single-origin cursor stays {@code base64(offset)}.
 */
public final class OriginCursor {

    private static final Pattern MULTI = Pattern.compile("o1\\|([0-9a-f]{16})\\|(\\d{1,9})");
    private static final Pattern SINGLE = Pattern.compile("\\d{1,9}");

    /** A decoded cursor: the offset to serve, or a mismatch / invalid outcome that serves page 1. */
    public record Decoded(int offset, boolean mismatch, boolean invalid) {
    }

    private OriginCursor() {
    }

    /** The first 16 hex characters of SHA-256 over the newline-joined ascending resolved origin ids. */
    public static String fingerprint(List<String> ascendingResolvedIds) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(String.join("\n", ascendingResolvedIds).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, 16);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    public static String encode(String fingerprint, int offset) {
        return Base64.getEncoder().encodeToString(("o1|" + fingerprint + "|" + offset)
                .getBytes(StandardCharsets.UTF_8));
    }

    /**
     * A blank cursor is page 1. A multi cursor with this fingerprint gives its offset; with another fingerprint, or a
     * single-origin cursor, it is a mismatch; anything else is invalid.
     */
    public static Decoded decode(String cursor, String fingerprint) {
        if (cursor == null || cursor.isBlank()) {
            return new Decoded(0, false, false);
        }
        String text = text(cursor);
        if (text == null) {
            return new Decoded(0, false, true);
        }
        Matcher multi = MULTI.matcher(text);
        if (multi.matches()) {
            return multi.group(1).equals(fingerprint)
                    ? new Decoded(Integer.parseInt(multi.group(2)), false, false)
                    : new Decoded(0, true, false);
        }
        return SINGLE.matcher(text).matches() ? new Decoded(0, true, false) : new Decoded(0, false, true);
    }

    /** Whether {@code cursor} is a well-formed multi-origin cursor (a single-origin request treats it as a mismatch). */
    public static boolean isMultiCursor(String cursor) {
        String text = cursor == null ? null : text(cursor);
        return text != null && MULTI.matcher(text).matches();
    }

    private static String text(String cursor) {
        try {
            return new String(Base64.getDecoder().decode(cursor), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
