package io.effective.retrieval.cli.sexpr;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Feature 184 (T017/US2, SC-002): one case per structured-error code asserting the EXACT
 * {@code {error, at, suggestion}} triple. Covers all 15 codes incl. the {@code (risk)}→missing_target
 * vs {@code (risk :projectRoot …)}→unsupported_in_cli distinction and the feature-189
 * {@code missing_key} (validate without {@code :intent}) vs compiler-side {@code missing_value}
 * (blank {@code :intent}) distinction.
 */
class SExprParseErrorMatrixTest {

    private static ParseError error(String expr) {
        try {
            SExprForm form = SExprParser.parse(expr);
            SExprValidator.validate(form);
            SExprCompiler.compile(form);
        } catch (SExprParseException ex) {
            return ex.parseError();
        }
        throw new AssertionError("expected a parse error for: " + expr);
    }

    @Test
    void emptyInput() {
        assertThat(error("   ")).isEqualTo(new ParseError("empty_input", 1,
                "provide an S-expression, e.g. `(find PatientService)`"));
    }

    @Test
    void unbalancedParensMissingClose() {
        // A bare unterminated form (no dangling key) → unbalanced_parens at end+1.
        assertThat(error("(find PatientService")).isEqualTo(
                new ParseError("unbalanced_parens", 21, "add the missing `)`"));
    }

    @Test
    void danglingKeyAtEofIsTheMoreSpecificMissingValue() {
        // US2.1's literal `(find … :kind` conflates two faults; the parser reports the inner-most
        // (the key lacks a value) — more actionable than a bare unbalanced_parens. `at` still = end+1.
        assertThat(error("(find PatientService :kind")).isEqualTo(
                new ParseError("missing_value", 27, "supply a value after `:kind`"));
    }

    @Test
    void unbalancedParensMissingOpen() {
        assertThat(error("find X)")).isEqualTo(new ParseError("unbalanced_parens", 1, "wrap in `( … )`"));
    }

    @Test
    void unterminatedString() {
        assertThat(error("(risk X :projectRoot `/srv")).isEqualTo(
                new ParseError("unterminated_string", 27, "close the backtick string with `` ` ``"));
    }

    @Test
    void badDelimiter() {
        assertThat(error("(find \"PatientService\")")).isEqualTo(
                new ParseError("bad_delimiter", 7, "use backticks `` ` `` for quoted values, or a bare atom"));
    }

    @Test
    void nestedForm() {
        assertThat(error("(find (x))")).isEqualTo(new ParseError("nested_form", 7,
                "the grammar is flat: `(op target :key value …)` — no nested forms"));
    }

    @Test
    void trailingInput() {
        assertThat(error("(find X) extra")).isEqualTo(
                new ParseError("trailing_input", 10, "remove input after the closing `)`"));
    }

    @Test
    void missingTarget() {
        assertThat(error("(find :kind java.class)")).isEqualTo(new ParseError("missing_target", 2,
                "supply a target, e.g. `(find PatientService …)`"));
    }

    @Test
    void missingValue() {
        assertThat(error("(find X :kind)")).isEqualTo(
                new ParseError("missing_value", 14, "supply a value after `:kind`"));
    }

    @Test
    void duplicateKey() {
        assertThat(error("(find X :kind a :kind b)")).isEqualTo(
                new ParseError("duplicate_key", 17, "`:kind` appears twice; keep one"));
    }

    @Test
    void unknownOpWithNearestMatch() {
        assertThat(error("(FIND X)")).isEqualTo(new ParseError("unknown_op", 2, "did you mean `find`?"));
        assertThat(error("(fnd X)")).isEqualTo(new ParseError("unknown_op", 2, "did you mean `find`?"));
    }

    @Test
    void unknownOpFarFromAnyValidListsAll() {
        assertThat(error("(frobnicate X)")).isEqualTo(new ParseError("unknown_op", 2,
                "valid ops: change-packet, explain, find, related, risk, tests-for, trace, validate"));
    }

    @Test
    void unknownKeyWithNearestMatch() {
        assertThat(error("(find X :kindz java.class)").error()).isEqualTo("unknown_key");
        assertThat(error("(find X :kindz java.class)").at()).isEqualTo(9);
        assertThat(error("(find X :kindz java.class)").suggestion()).isEqualTo("did you mean `kind`?");
    }

    @Test
    void keyNotAllowedForOp() {
        assertThat(error("(tests-for X :budget 10)")).isEqualTo(new ParseError("key_not_allowed_for_op", 14,
                "`tests-for` accepts: target"));
    }

    @Test
    void ambiguousTrace() {
        assertThat(error("(trace :entrypoint E :table T)")).isEqualTo(new ParseError("ambiguous_trace", 22,
                "use exactly one of `:entrypoint` or `:table`"));
    }

    // Feature 189 REWRITE (was unsupportedInCliValidateIntent — that input now COMPILES, FR-002):
    // the NEW 15th code, produced by a bare `(validate X)` (FR-003). unsupported_in_cli completeness
    // survives via unsupportedInCliExplainAction + riskTargetlessProjectRootIsUnsupportedInCli below.
    @Test
    void missingKeyValidateWithoutIntent() {
        assertThat(error("(validate X)")).isEqualTo(new ParseError("missing_key", 2,
                "add `:intent <rename|delete|signature-change|move>` — required for `validate`"));
    }

    @Test
    void missingValueCompilerSideForBlankValidateIntent() {
        // Feature 189 (C1): the parser accepts an empty backtick STRING as a present value, so this
        // missing_value is produced COMPILER-side at the VALUE column (the parser-side case is missingValue above).
        assertThat(error("(validate X :intent ``)")).isEqualTo(new ParseError("missing_value", 21,
                "supply a non-blank value after `:intent`: rename|delete|signature-change|move"));
    }

    @Test
    void unsupportedInCliExplainAction() {
        ParseError e = error("(explain X :action inspect)");
        assertThat(e.error()).isEqualTo("unsupported_in_cli");
        assertThat(e.at()).isEqualTo(12);
        assertThat(e.suggestion()).contains("deferred");
    }

    @Test
    void riskNoTargetNoKeyIsMissingTarget() {
        assertThat(error("(risk)")).isEqualTo(new ParseError("missing_target", 2,
                "supply a target, e.g. `(risk PatientServiceImpl#savePatient)`"));
    }

    @Test
    void riskTargetlessProjectRootIsUnsupportedInCli() {
        ParseError e = error("(risk :projectRoot `/srv`)");
        assertThat(e.error()).isEqualTo("unsupported_in_cli");
        assertThat(e.at()).isEqualTo(7);
        assertThat(e.suggestion()).isEqualTo("target-less `risk` is not supported; supply a target");
    }
}
