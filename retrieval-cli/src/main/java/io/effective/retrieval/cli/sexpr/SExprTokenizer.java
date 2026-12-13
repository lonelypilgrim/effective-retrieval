package io.effective.retrieval.cli.sexpr;

import java.util.ArrayList;
import java.util.List;

/**
 * Feature 184: the S-expression tokenizer (contract {@code sexpr-grammar.md} §Tokenizer).
 *
 * <ul>
 *   <li>Whitespace (space/tab/newline/CR) separates tokens; runs collapse; leading/trailing tolerated.</li>
 *   <li>{@code (} → LPAREN, {@code )} → RPAREN.</li>
 *   <li>A token starting with a backtick → STRING: consume to the next backtick; content (spaces +
 *       punctuation) preserved, delimiters stripped; unterminated → {@code unterminated_string}
 *       at {@code length + 1}.</li>
 *   <li>A token starting with {@code "} → {@code bad_delimiter}.</li>
 *   <li>A token starting with {@code :} → KEY (the {@code :} stripped from {@code text}).</li>
 *   <li>Otherwise → ATOM: the maximal run of non-whitespace, non-paren chars (interior
 *       {@code # . :} kept).</li>
 * </ul>
 *
 * {@code startCol} is the 1-based index of a token's first char.
 */
public final class SExprTokenizer {

    private static final char BACKTICK = '`';

    private SExprTokenizer() {
    }

    /** Tokenizes {@code input}; the returned list ends with an {@link SExprToken.Type#EOF} token. */
    public static List<SExprToken> tokenize(String input) {
        List<SExprToken> tokens = new ArrayList<>();
        int n = input.length();
        int i = 0;
        while (i < n) {
            char c = input.charAt(i);
            if (isWhitespace(c)) {
                i++;
                continue;
            }
            int startCol = i + 1; // 1-based
            if (c == '(') {
                tokens.add(new SExprToken(SExprToken.Type.LPAREN, "(", startCol));
                i++;
            } else if (c == ')') {
                tokens.add(new SExprToken(SExprToken.Type.RPAREN, ")", startCol));
                i++;
            } else if (c == BACKTICK) {
                int end = input.indexOf(BACKTICK, i + 1);
                if (end < 0) {
                    throw new SExprParseException(ErrorCode.UNTERMINATED_STRING, n + 1,
                            "close the backtick string with `` ` ``");
                }
                String content = input.substring(i + 1, end);
                tokens.add(new SExprToken(SExprToken.Type.STRING, content, startCol));
                i = end + 1;
            } else if (c == '"') {
                throw new SExprParseException(ErrorCode.BAD_DELIMITER, startCol,
                        "use backticks `` ` `` for quoted values, or a bare atom");
            } else if (c == ':') {
                int j = i + 1;
                while (j < n && !isWhitespace(input.charAt(j)) && input.charAt(j) != '(' && input.charAt(j) != ')') {
                    j++;
                }
                String keyName = input.substring(i + 1, j); // ':' stripped
                tokens.add(new SExprToken(SExprToken.Type.KEY, keyName, startCol));
                i = j;
            } else {
                int j = i;
                while (j < n && !isWhitespace(input.charAt(j)) && input.charAt(j) != '(' && input.charAt(j) != ')') {
                    j++;
                }
                tokens.add(new SExprToken(SExprToken.Type.ATOM, input.substring(i, j), startCol));
                i = j;
            }
        }
        tokens.add(new SExprToken(SExprToken.Type.EOF, "", n + 1));
        return tokens;
    }

    private static boolean isWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r';
    }
}
