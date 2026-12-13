package io.effective.retrieval.core.api.model.review;

import java.util.Locale;
import java.util.Optional;

/**
 * Feature 212 (RC1a): how a caller-supplied {@link ReviewTarget#ref()} is interpreted.
 * Wire tokens: {@code artifactId}, {@code path}, {@code name}.
 */
public enum TargetKind {
    ARTIFACT_ID("artifactId"),
    PATH("path"),
    NAME("name");

    private final String token;

    TargetKind(String token) {
        this.token = token;
    }

    /** The camelCase wire token for this kind. */
    public String token() {
        return token;
    }

    /** Parse a wire token (case-insensitive) into a {@link TargetKind}; empty for an unknown token. */
    public static Optional<TargetKind> fromToken(String token) {
        if (token == null) {
            return Optional.empty();
        }
        String normalized = token.trim().toLowerCase(Locale.ROOT);
        for (TargetKind kind : values()) {
            if (kind.token.toLowerCase(Locale.ROOT).equals(normalized)) {
                return Optional.of(kind);
            }
        }
        return Optional.empty();
    }
}
