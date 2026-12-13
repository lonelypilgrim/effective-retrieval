package io.effective.retrieval.cli.sexpr;

/**
 * Feature 184: the structured parse/validation error triple (FR-013).
 *
 * @param error      the stable machine code, the lowercase snake string of an {@link ErrorCode}
 *                   (e.g. {@code "unknown_op"})
 * @param at         the 1-based character offset of the failure in the raw input (FR-014)
 * @param suggestion a concrete, actionable hint (deterministic; FR-016)
 */
public record ParseError(String error, int at, String suggestion) {

    /** Builds a {@link ParseError} from an {@link ErrorCode}, position, and suggestion. */
    public static ParseError of(ErrorCode code, int at, String suggestion) {
        return new ParseError(code.wireName(), at, suggestion);
    }
}
