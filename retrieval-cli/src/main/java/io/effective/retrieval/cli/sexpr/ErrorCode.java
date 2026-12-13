package io.effective.retrieval.cli.sexpr;

import java.util.Locale;

/**
 * Feature 184: the structured parse/validation error codes (15). {@link #wireName()} returns the
 * lowercase snake string the {@link ParseError#error()} field carries (e.g. {@code UNKNOWN_OP} →
 * {@code "unknown_op"}).
 */
public enum ErrorCode {
    EMPTY_INPUT,
    UNBALANCED_PARENS,
    UNTERMINATED_STRING,
    BAD_DELIMITER,
    NESTED_FORM,
    TRAILING_INPUT,
    MISSING_TARGET,
    MISSING_VALUE,
    /** Feature 189: a key REQUIRED by the op's CLI command is absent (e.g. validate's {@code :intent}). */
    MISSING_KEY,
    DUPLICATE_KEY,
    UNKNOWN_OP,
    UNKNOWN_KEY,
    KEY_NOT_ALLOWED_FOR_OP,
    AMBIGUOUS_TRACE,
    UNSUPPORTED_IN_CLI;

    /** The lowercase snake-case wire string (e.g. {@code "unknown_op"}). */
    public String wireName() {
        return name().toLowerCase(Locale.ROOT);
    }
}
