package io.effective.retrieval.mcp.madd;

import java.security.SecureRandom;
import java.util.Base64;

/**
 * Feature 179 (data-model) — a collision-resistant opaque handle minted when a payload is cached.
 * Format: {@code rh_} + base64url(20 random bytes from {@link SecureRandom}), no padding.
 */
public final class ResultHandle {
    public static final String PREFIX = "rh_";
    private static final int ENTROPY_BYTES = 20;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();

    private ResultHandle() {
    }

    /** Mints a fresh handle: {@code rh_} + base64url(20 random bytes), no padding. */
    public static String mint() {
        byte[] entropy = new byte[ENTROPY_BYTES];
        RANDOM.nextBytes(entropy);
        return PREFIX + ENCODER.encodeToString(entropy);
    }

    /** True when {@code value} has the {@code rh_} prefix (cheap shape check). */
    public static boolean looksLikeHandle(String value) {
        return value != null && value.startsWith(PREFIX) && value.length() > PREFIX.length();
    }
}
