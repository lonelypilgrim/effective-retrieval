package io.effective.retrieval.cli.sexpr;

/**
 * Feature 184: thrown by the tokenizer, parser, validator, or compiler on any parse/validation
 * failure. Carries the structured {@link ParseError} so the {@code q} command can emit the
 * {@code {error, at, suggestion}} triple without dispatching any tool (FR-013).
 */
public final class SExprParseException extends RuntimeException {

    private final transient ParseError parseError;

    public SExprParseException(ParseError parseError) {
        super(parseError.error() + " at " + parseError.at() + ": " + parseError.suggestion());
        this.parseError = parseError;
    }

    public SExprParseException(ErrorCode code, int at, String suggestion) {
        this(ParseError.of(code, at, suggestion));
    }

    public ParseError parseError() {
        return parseError;
    }
}
