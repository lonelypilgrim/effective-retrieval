package io.effective.retrieval.core.api.model.review;

import java.util.Locale;
import java.util.Optional;

/**
 * Feature 215 (RC2b): the kind of architecture claim a {@link ClaimCheck} fact-checks against the graph.
 * Wire tokens are kebab-case.
 */
public enum ClaimType {
    DEPENDS_ONLY_ON("depends-only-on"),
    NO_CYCLE("no-cycle"),
    LIVES_IN_LAYER("lives-in-layer");

    private final String token;

    ClaimType(String token) {
        this.token = token;
    }

    public String token() {
        return token;
    }

    public static Optional<ClaimType> fromToken(String token) {
        if (token == null) {
            return Optional.empty();
        }
        String normalized = token.trim().toLowerCase(Locale.ROOT);
        for (ClaimType t : values()) {
            if (t.token.equals(normalized)) {
                return Optional.of(t);
            }
        }
        return Optional.empty();
    }
}
