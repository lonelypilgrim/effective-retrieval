package io.effective.retrieval.cli.sexpr;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Feature 184 (FR-014, SC-002): the EXACT 1-based {@code at} offset for each structured error, asserted
 * independently of the suggestion text. Token-positioned errors point at the offending token; end-of-input
 * errors point at {@code length + 1}; {@code empty_input} at 1.
 */
class SExprErrorPositionTest {

    private static ParseError err(String expr) {
        try {
            SExprForm form = SExprParser.parse(expr);
            SExprValidator.validate(form);
            SExprCompiler.compile(form);
        } catch (SExprParseException ex) {
            return ex.parseError();
        }
        throw new AssertionError("expected error: " + expr);
    }

    private static void assertAt(String expr, String code, int at) {
        ParseError e = err(expr);
        assertThat(e.error()).as(expr + " code").isEqualTo(code);
        assertThat(e.at()).as(expr + " at").isEqualTo(at);
    }

    @Test
    void emptyInputAtOne() {
        assertAt("", "empty_input", 1);
        assertAt("    ", "empty_input", 1);
    }

    @Test
    void unbalancedParensPositions() {
        assertAt("find X)", "unbalanced_parens", 1);     // missing open → col 1
        assertAt("(find X", "unbalanced_parens", 8);     // missing close → end+1
        assertAt("()", "unbalanced_parens", 3);          // no op → end+1
    }

    @Test
    void unterminatedStringAtEndPlusOne() {
        assertAt("(risk R :projectRoot `/srv", "unterminated_string", 27);
    }

    @Test
    void badDelimiterAtQuoteColumn() {
        assertAt("(find \"X\")", "bad_delimiter", 7);
        assertAt("(find X :kind \"j\")", "bad_delimiter", 15);
    }

    @Test
    void nestedFormAtInnerParenColumn() {
        assertAt("(find (x))", "nested_form", 7);
        assertAt("(find X (y))", "nested_form", 9);
    }

    @Test
    void trailingInputAtFirstStrayToken() {
        assertAt("(find X) extra", "trailing_input", 10);
        assertAt("(tests-for A) (find B)", "trailing_input", 15);
    }

    @Test
    void missingTargetAtOpColumn() {
        assertAt("(find :kind java.class)", "missing_target", 2);
        assertAt("(related :depth 2)", "missing_target", 2);
    }

    @Test
    void missingValueAtKeyOrEnd() {
        assertAt("(find X :kind)", "missing_value", 14);   // ')' column
        assertAt("(find X :kind", "missing_value", 14);    // end+1
    }

    @Test
    void duplicateKeyAtSecondKeyColumn() {
        assertAt("(find X :kind a :kind b)", "duplicate_key", 17);
    }

    @Test
    void unknownOpAtOpColumn() {
        assertAt("(zzzzzz X)", "unknown_op", 2);
    }

    @Test
    void unknownKeyAtKeyColumn() {
        assertAt("(find X :zzzzzz v)", "unknown_key", 9);
    }

    @Test
    void keyNotAllowedAtKeyColumn() {
        assertAt("(tests-for X :budget 10)", "key_not_allowed_for_op", 14);
    }

    @Test
    void ambiguousTraceAtSecondOfEntrypointTable() {
        assertAt("(trace :entrypoint E :table T)", "ambiguous_trace", 22);
    }

    @Test
    void unsupportedInCliAtOffendingKey() {
        // Feature 189 REWRITE: validate's `:intent` now compiles (FR-002) — the code's position
        // contract is carried by the surviving producers (explain key col / risk op-adjacent key col).
        assertAt("(explain X :verbose true)", "unsupported_in_cli", 12);
        assertAt("(risk :projectRoot `/srv`)", "unsupported_in_cli", 7);
    }

    @Test
    void missingKeyAtOpColumnAndBlankIntentAtValueColumn() {
        // Feature 189: absent `:intent` is attributed to the OP (col 2); a present-but-blank value is
        // attributed to the VALUE token (the opening backtick column).
        assertAt("(validate X)", "missing_key", 2);
        assertAt("(validate X :intent ``)", "missing_value", 21);
        assertAt("(validate X :intent ` `)", "missing_value", 21);
    }
}
