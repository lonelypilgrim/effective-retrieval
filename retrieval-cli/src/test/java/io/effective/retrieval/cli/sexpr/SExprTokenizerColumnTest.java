package io.effective.retrieval.cli.sexpr;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.sexpr.SExprToken.Type;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Feature 184 (FR-014): precise 1-based column reporting and token classification. */
class SExprTokenizerColumnTest {

    private static SExprToken tokenAt(String input, int index) {
        return SExprTokenizer.tokenize(input).get(index);
    }

    @Test
    void keyStartColPointsAtTheColon() {
        // "(find X :kind java)" — the ':' of :kind is at 1-based column 9.
        SExprToken key = tokenAt("(find X :kind java)", 3);
        assertThat(key.type()).isEqualTo(Type.KEY);
        assertThat(key.text()).isEqualTo("kind");
        assertThat(key.startCol()).isEqualTo(9);
    }

    @Test
    void backtickStringStartColPointsAtOpeningBacktick() {
        // "(risk R :projectRoot `/a/b`)" — opening backtick at column 22.
        SExprToken str = SExprTokenizer.tokenize("(risk R :projectRoot `/a/b`)").stream()
                .filter(t -> t.type() == Type.STRING).findFirst().orElseThrow();
        assertThat(str.text()).isEqualTo("/a/b");
        assertThat(str.startCol()).isEqualTo(22);
    }

    @Test
    void eofTokenIsAtLengthPlusOne() {
        List<SExprToken> tokens = SExprTokenizer.tokenize("(risk)");
        SExprToken eof = tokens.get(tokens.size() - 1);
        assertThat(eof.type()).isEqualTo(Type.EOF);
        assertThat(eof.startCol()).isEqualTo(7);
    }

    @Test
    void tabAndNewlineSeparateTokens() {
        List<SExprToken> tokens = SExprTokenizer.tokenize("(find\tX\n:kind\tjava)");
        assertThat(tokens).extracting(SExprToken::type).containsExactly(
                Type.LPAREN, Type.ATOM, Type.ATOM, Type.KEY, Type.ATOM, Type.RPAREN, Type.EOF);
    }

    @Test
    void parensAdjacentToAtomsAreSeparateTokens() {
        List<SExprToken> tokens = SExprTokenizer.tokenize("(tests-for X)");
        assertThat(tokens).extracting(SExprToken::text).containsExactly(
                "(", "tests-for", "X", ")", "");
    }

    @Test
    void emptyBacktickStringIsEmptyContent() {
        SExprToken str = SExprTokenizer.tokenize("(find ``)").stream()
                .filter(t -> t.type() == Type.STRING).findFirst().orElseThrow();
        assertThat(str.text()).isEmpty();
    }

    @Test
    void keyImmediatelyFollowedByParenStopsAtParen() {
        // "(find X :kind)" — :kind ends at the ')', text is "kind".
        List<SExprToken> tokens = SExprTokenizer.tokenize("(find X :kind)");
        assertThat(tokens).extracting(SExprToken::type).containsExactly(
                Type.LPAREN, Type.ATOM, Type.ATOM, Type.KEY, Type.RPAREN, Type.EOF);
        assertThat(tokens.get(3).text()).isEqualTo("kind");
    }
}
