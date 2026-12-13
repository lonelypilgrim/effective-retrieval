package io.effective.retrieval.cli.sexpr;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.cli.sexpr.SExprToken.Type;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Feature 184 (T008/US1): golden token streams + 1-based columns for the frozen tokenizer. */
class SExprTokenizerTest {

    @Test
    void tokenizesFindWithKindAndExactColumns() {
        List<SExprToken> tokens = SExprTokenizer.tokenize("(find PatientService :kind java.class)");

        assertThat(tokens).containsExactly(
                new SExprToken(Type.LPAREN, "(", 1),
                new SExprToken(Type.ATOM, "find", 2),
                new SExprToken(Type.ATOM, "PatientService", 7),
                new SExprToken(Type.KEY, "kind", 22),
                new SExprToken(Type.ATOM, "java.class", 28),
                new SExprToken(Type.RPAREN, ")", 38),
                new SExprToken(Type.EOF, "", 39));
    }

    @Test
    void bareAtomsKeepInteriorHashDotColon() {
        assertThat(SExprTokenizer.tokenize("db.table:obs")).first()
                .isEqualTo(new SExprToken(Type.ATOM, "db.table:obs", 1));
        assertThat(SExprTokenizer.tokenize("Foo#bar")).first()
                .isEqualTo(new SExprToken(Type.ATOM, "Foo#bar", 1));
        assertThat(SExprTokenizer.tokenize("java.class")).first()
                .isEqualTo(new SExprToken(Type.ATOM, "java.class", 1));
    }

    @Test
    void backtickStringPreservesSpacesAndPunctuationAndStripsDelimiters() {
        List<SExprToken> tokens = SExprTokenizer.tokenize("(risk :projectRoot `/srv/openmrs/path with spaces`)");

        assertThat(tokens).contains(new SExprToken(Type.STRING, "/srv/openmrs/path with spaces", 20));
    }

    @Test
    void whitespaceRunsCollapseAndDoNotShiftColumnsOfFollowingTokens() {
        List<SExprToken> tokens = SExprTokenizer.tokenize("(find    X)");

        assertThat(tokens).containsExactly(
                new SExprToken(Type.LPAREN, "(", 1),
                new SExprToken(Type.ATOM, "find", 2),
                new SExprToken(Type.ATOM, "X", 10),
                new SExprToken(Type.RPAREN, ")", 11),
                new SExprToken(Type.EOF, "", 12));
    }

    @Test
    void leadingAndTrailingWhitespaceTolerated() {
        assertThat(SExprTokenizer.tokenize("  (tests-for X)  ")).containsExactly(
                new SExprToken(Type.LPAREN, "(", 3),
                new SExprToken(Type.ATOM, "tests-for", 4),
                new SExprToken(Type.ATOM, "X", 14),
                new SExprToken(Type.RPAREN, ")", 15),
                new SExprToken(Type.EOF, "", 18));
    }

    @Test
    void unterminatedBacktickThrowsAtEndPlusOne() {
        assertThatThrownBy(() -> SExprTokenizer.tokenize("(risk `/srv"))
                .isInstanceOf(SExprParseException.class)
                .extracting(ex -> ((SExprParseException) ex).parseError())
                .isEqualTo(new ParseError("unterminated_string", 12, "close the backtick string with `` ` ``"));
    }

    @Test
    void doubleQuoteIsBadDelimiterAtTokenColumn() {
        assertThatThrownBy(() -> SExprTokenizer.tokenize("(find \"PatientService\")"))
                .isInstanceOf(SExprParseException.class)
                .extracting(ex -> ((SExprParseException) ex).parseError())
                .isEqualTo(new ParseError("bad_delimiter", 7,
                        "use backticks `` ` `` for quoted values, or a bare atom"));
    }
}
