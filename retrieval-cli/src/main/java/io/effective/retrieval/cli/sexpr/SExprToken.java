package io.effective.retrieval.cli.sexpr;

/**
 * Feature 184: one lexical token from the S-expression tokenizer.
 *
 * @param type     the token kind
 * @param text     the token text — for {@link Type#KEY} the leading {@code :} is stripped; for
 *                 {@link Type#STRING} the backtick delimiters are stripped (interior content,
 *                 including whitespace/punctuation, preserved); for {@link Type#ATOM} the maximal
 *                 bare run (interior {@code # . :} kept)
 * @param startCol the 1-based column of the token's first character in the raw input (for KEY this
 *                 is the {@code :})
 */
public record SExprToken(Type type, String text, int startCol) {

    public enum Type { LPAREN, RPAREN, ATOM, STRING, KEY, EOF }
}
