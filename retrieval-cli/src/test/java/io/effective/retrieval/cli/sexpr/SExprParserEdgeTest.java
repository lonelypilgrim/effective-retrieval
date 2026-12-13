package io.effective.retrieval.cli.sexpr;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** Feature 184: structural parser edge cases (empty forms, EOF positions, nesting, trailing). */
class SExprParserEdgeTest {

    private static String code(String expr) {
        try {
            SExprParser.parse(expr);
        } catch (SExprParseException ex) {
            return ex.parseError().error();
        }
        return "<ok>";
    }

    private static int at(String expr) {
        try {
            SExprParser.parse(expr);
        } catch (SExprParseException ex) {
            return ex.parseError().at();
        }
        throw new AssertionError("no error: " + expr);
    }

    @Test
    void nullAndBlankAreEmptyInput() {
        assertThat(code(null)).isEqualTo("empty_input");
        assertThat(code("")).isEqualTo("empty_input");
        assertThat(code("   \t\n ")).isEqualTo("empty_input");
        assertThat(at("")).isEqualTo(1);
    }

    @Test
    void emptyFormHasNoOp() {
        // "()" — the op slot is the RPAREN → unbalanced (no operation present).
        assertThat(code("()")).isEqualTo("unbalanced_parens");
        assertThat(at("()")).isEqualTo(3);
    }

    @Test
    void opOnlyFormParses() {
        SExprForm form = SExprParser.parse("(risk)");
        assertThat(form.op()).isEqualTo("risk");
        assertThat(form.target()).isNull();
        assertThat(form.keyValues()).isEmpty();
    }

    @Test
    void missingCloseParenAtEndOfInput() {
        assertThat(code("(find X")).isEqualTo("unbalanced_parens");
        assertThat(at("(find X")).isEqualTo(8); // length + 1
    }

    @Test
    void missingOpenParenReportsColumnOne() {
        assertThat(code("find X)")).isEqualTo("unbalanced_parens");
        assertThat(at("find X)")).isEqualTo(1);
    }

    @Test
    void nestedFormAfterOpIsRejected() {
        assertThat(code("(find (x))")).isEqualTo("nested_form");
        assertThat(at("(find (x))")).isEqualTo(7);
    }

    @Test
    void nestedFormAtOpPositionIsRejected() {
        assertThat(code("((find) X)")).isEqualTo("nested_form");
        assertThat(at("((find) X)")).isEqualTo(2);
    }

    @Test
    void thirdBarePositionalIsTrailing() {
        assertThat(code("(explain A B C)")).isEqualTo("trailing_input");
    }

    @Test
    void trailingTokensAfterCloseRejected() {
        assertThat(code("(find X) (find Y)")).isEqualTo("trailing_input");
        assertThat(at("(find X) extra")).isEqualTo(10);
    }

    @Test
    void keyWithoutValueAtEofIsMissingValue() {
        assertThat(code("(find X :kind")).isEqualTo("missing_value");
        assertThat(at("(find X :kind")).isEqualTo(14); // length + 1
    }

    @Test
    void keyFollowedByCloseParenIsMissingValue() {
        assertThat(code("(find X :kind)")).isEqualTo("missing_value");
        assertThat(at("(find X :kind)")).isEqualTo(14); // the ')' column
    }

    @Test
    void leadingKeyWhereOpExpectedIsUnknownOp() {
        assertThat(code("(:kind X)")).isEqualTo("unknown_op");
    }

    @Test
    void backtickValueAfterKeyParses() {
        SExprForm form = SExprParser.parse("(find X :path `src/main/java`)");
        assertThat(form.keyValues()).singleElement()
                .extracting(SExprForm.KeyValue::value).isEqualTo("src/main/java");
    }

    @Test
    void multipleBacktickValuesEachPreserved() {
        SExprForm form = SExprParser.parse("(trace `A B` `C D` :links `x,y`)");
        assertThat(form.target()).isEqualTo("A B");
        assertThat(form.secondTarget()).isEqualTo("C D");
        assertThat(form.keyValues()).singleElement()
                .extracting(SExprForm.KeyValue::value).isEqualTo("x,y");
    }

    @Test
    void doubleQuoteAnywhereIsBadDelimiter() {
        assertThatThrownBy(() -> SExprParser.parse("(find X :kind \"java\")"))
                .isInstanceOf(SExprParseException.class)
                .extracting(ex -> ((SExprParseException) ex).parseError().error())
                .isEqualTo("bad_delimiter");
    }
}
