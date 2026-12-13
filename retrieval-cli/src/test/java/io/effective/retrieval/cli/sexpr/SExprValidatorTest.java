package io.effective.retrieval.cli.sexpr;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import org.junit.jupiter.api.Test;

/**
 * Feature 184 (FR-003..005, FR-013): validator vocabulary + per-op key checks and the deterministic
 * first-failure precedence (op known → target → key known → key-allowed → duplicate).
 */
class SExprValidatorTest {

    private static ParseError reject(String expr) {
        try {
            SExprValidator.validate(SExprParser.parse(expr));
        } catch (SExprParseException ex) {
            return ex.parseError();
        }
        throw new AssertionError("expected rejection: " + expr);
    }

    @Test
    void validFormsPassValidation() {
        for (String ok : new String[]{
                "(find X :kind java.class)", "(related Y :depth 2 :format json)",
                "(change-packet Z :budget 4096 :intent rename)",
                "(trace A :to B :depth 6 :paths 3 :direction forward :links calls :format json)",
                "(trace :entrypoint E :table T)", // ambiguity is a COMPILER concern, not validation
                "(validate V :intent rename)", "(tests-for T)",
                "(risk R :projectRoot `/srv`)", "(explain A :format json)"}) {
            assertThatCode(() -> SExprValidator.validate(SExprParser.parse(ok))).as(ok).doesNotThrowAnyException();
        }
    }

    @Test
    void keyNotAllowedListsTheOpsPermittedKeysSorted() {
        ParseError e = reject("(related Y :budget 10)");
        assertThat(e.error()).isEqualTo("key_not_allowed_for_op");
        assertThat(e.suggestion()).isEqualTo("`related` accepts: depth, format, target");
    }

    @Test
    void keyNotAllowedForChangePacketAndValidate() {
        assertThat(reject("(change-packet Z :kind k)").error()).isEqualTo("key_not_allowed_for_op");
        assertThat(reject("(validate V :depth 2)").error()).isEqualTo("key_not_allowed_for_op");
        assertThat(reject("(find X :entrypoint E)").error()).isEqualTo("key_not_allowed_for_op");
    }

    @Test
    void unknownKeyFarFromAnyListsTheSortedFrozenSet() {
        ParseError e = reject("(find X :zzzzzz v)");
        assertThat(e.error()).isEqualTo("unknown_key");
        assertThat(e.suggestion()).startsWith("valid keys: ").contains("action").contains("verbose");
    }

    @Test
    void duplicateKeyDetectedOnSecondOccurrence() {
        ParseError e = reject("(find X :kind a :kind b)");
        assertThat(e.error()).isEqualTo("duplicate_key");
        assertThat(e.at()).isEqualTo(17);
    }

    @Test
    void precedenceUnknownOpBeatsEverythingElse() {
        // unknown op AND missing target AND unknown key — unknown_op wins (checked first).
        assertThat(reject("(frob :wibble v)").error()).isEqualTo("unknown_op");
    }

    @Test
    void precedenceMissingTargetBeatsKeyChecks() {
        // missing target AND a key-not-allowed — missing_target wins (target checked before keys).
        assertThat(reject("(find :budget 10)").error()).isEqualTo("missing_target");
    }

    @Test
    void precedenceUnknownKeyBeatsKeyNotAllowed() {
        // first key unknown, second not-allowed — unknown_key (the first failure) wins.
        assertThat(reject("(find X :wibble v :budget 10)").error()).isEqualTo("unknown_key");
    }

    @Test
    void caseSensitiveOpsRejectUppercase() {
        assertThat(reject("(FIND X)").error()).isEqualTo("unknown_op");
        assertThat(reject("(Find X)").error()).isEqualTo("unknown_op");
    }

    @Test
    void secondPositionalRejectedForOpsThatTakeOneTarget() {
        // `find` (and every non-trace/explain op) takes a single target; a 2nd bare positional must
        // NOT be silently dropped — it is a trailing_input error at the 2nd positional's column.
        ParseError e = reject("(find X Y)");
        assertThat(e.error()).isEqualTo("trailing_input");
        assertThat(e.at()).isEqualTo(9); // 1-based column of `Y`
        assertThat(reject("(related X Y)").error()).isEqualTo("trailing_input");
        assertThat(reject("(change-packet X Y)").error()).isEqualTo("trailing_input");
        assertThat(reject("(validate X Y)").error()).isEqualTo("trailing_input");
        assertThat(reject("(tests-for X Y)").error()).isEqualTo("trailing_input");
        assertThat(reject("(risk X Y)").error()).isEqualTo("trailing_input");
    }

    @Test
    void validatePreCompilerContractsAreUnchangedBy189() {
        // Feature 189 changed ONLY compileValidate; the validator/parser contracts for validate hold:
        // missing target is the VALIDATOR's ALWAYS_REQUIRE_TARGET rule (fires BEFORE the compiler, M3) …
        ParseError target = reject("(validate :intent rename)");
        assertThat(target.error()).isEqualTo("missing_target");
        assertThat(target.at()).isEqualTo(2);
        assertThat(target.suggestion()).isEqualTo("supply a target, e.g. `(validate PatientService …)`");
        // … a non-frozen-for-validate key is still key_not_allowed_for_op with the sorted per-op list …
        ParseError format = reject("(validate X :intent rename :format json)");
        assertThat(format.error()).isEqualTo("key_not_allowed_for_op");
        assertThat(format.suggestion()).isEqualTo("`validate` accepts: intent, target");
        // … a duplicate `:intent` is still duplicate_key …
        assertThat(reject("(validate X :intent rename :intent delete)").error()).isEqualTo("duplicate_key");
        // … and a key WITHOUT a value token is still the PARSER's missing_value (the compiler-side
        // missing_value covers present-but-blank values only).
        assertThat(reject("(validate X :intent)").error()).isEqualTo("missing_value");
    }

    @Test
    void secondPositionalAcceptedForTraceAndExplain() {
        // trace/explain consume a 2nd bare positional as the `to` endpoint (CLI takes one).
        assertThatCode(() -> SExprValidator.validate(SExprParser.parse("(trace X Y)")))
                .doesNotThrowAnyException();
        assertThatCode(() -> SExprValidator.validate(SExprParser.parse("(explain X Y :format json)")))
                .doesNotThrowAnyException();
    }
}
