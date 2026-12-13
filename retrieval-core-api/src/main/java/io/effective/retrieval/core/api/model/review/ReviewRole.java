package io.effective.retrieval.core.api.model.review;

import java.util.Locale;
import java.util.Optional;

/**
 * Feature 212 (RC1a): the requested reviewer perspective for {@code assemble_review_context}.
 * {@link #CODE_REVIEWER} (212), {@link #TEST_REVIEWER} (213), and {@link #ARCHITECTURE_REVIEWER} (214,
 * facts; deterministic claimChecks land in RC2b/215) are all implemented; an unrecognized role token
 * returns a {@code role.not_available} diagnostic.
 *
 * <p>Wire tokens (input form) are kebab-case: {@code code-reviewer}, {@code test-reviewer},
 * {@code architecture-reviewer}. Use {@link #fromToken(String)} / {@link #token()} for the mapping.
 */
public enum ReviewRole {
    CODE_REVIEWER("code-reviewer"),
    TEST_REVIEWER("test-reviewer"),
    ARCHITECTURE_REVIEWER("architecture-reviewer");

    private final String token;

    ReviewRole(String token) {
        this.token = token;
    }

    /** The kebab-case wire token for this role. */
    public String token() {
        return token;
    }

    /**
     * Parse a wire token (case-insensitive) into a {@link ReviewRole}; {@link Optional#empty()} for an
     * unknown token (the caller emits an {@code error} diagnostic rather than fabricating a packet).
     */
    public static Optional<ReviewRole> fromToken(String token) {
        if (token == null) {
            return Optional.empty();
        }
        String normalized = token.trim().toLowerCase(Locale.ROOT);
        for (ReviewRole role : values()) {
            if (role.token.equals(normalized)) {
                return Optional.of(role);
            }
        }
        return Optional.empty();
    }
}
