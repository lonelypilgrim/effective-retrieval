package io.effective.retrieval.cli.sexpr;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.cli.sexpr.SExprCompiler.CompiledInvocation;
import org.junit.jupiter.api.Test;

/** Feature 184 (T010/US1): exact compiled argv for every op per contracts/op-map-compilation.md. */
class SExprCompilerArgvTest {

    private static String[] argv(String expr) {
        SExprForm form = SExprParser.parse(expr);
        SExprValidator.validate(form);
        return SExprCompiler.compile(form).argv();
    }

    private static CompiledInvocation compiled(String expr) {
        SExprForm form = SExprParser.parse(expr);
        SExprValidator.validate(form);
        return SExprCompiler.compile(form);
    }

    @Test
    void findEmitsSearchWithAllFlagsInFixedOrder() {
        assertThat(argv("(find PatientService :format json :kind java.class :producer p :path pp :module m :cursor c)"))
                .containsExactly("search", "PatientService", "--kind", "java.class", "--producer", "p",
                        "--path", "pp", "--module", "m", "--cursor", "c", "--format", "json");
    }

    @Test
    void findOnlyEmitsPresentKeys() {
        assertThat(argv("(find PatientService :kind java.class)"))
                .containsExactly("search", "PatientService", "--kind", "java.class");
        assertThat(compiled("(find PatientService)").command()).isEqualTo("search");
        assertThat(argv("(find PatientService)")).containsExactly("search", "PatientService");
    }

    @Test
    void relatedEmitsImpactWithMaxDepth() {
        assertThat(argv("(related PatientServiceImpl#savePatient :depth 2)"))
                .containsExactly("impact", "PatientServiceImpl#savePatient", "--max-depth", "2");
    }

    @Test
    void changePacketEmitsFixContextWithTokenBudgetAndIntent() {
        assertThat(argv("(change-packet PSImpl#save :budget 4096 :intent rename)"))
                .containsExactly("fix-context", "PSImpl#save", "--token-budget", "4096", "--intent", "rename");
    }

    @Test
    void traceWithToEmitsTraverseSecondPositional() {
        assertThat(argv("(trace PSImpl#save :to obs_table :depth 6)"))
                .containsExactly("traverse", "PSImpl#save", "obs_table", "--max-depth", "6");
    }

    @Test
    void traceWithAllPairwiseFlagsInFixedOrder() {
        assertThat(argv("(trace A :format json :links calls :direction forward :paths 3 :to B :depth 4)"))
                .containsExactly("traverse", "A", "B", "--max-depth", "4", "--max-paths", "3",
                        "--direction", "forward", "--link-types", "calls", "--format", "json");
    }

    @Test
    void traceEntrypointEmitsTraceBoundaryFlow() {
        assertThat(argv("(trace :entrypoint E :depth 5)"))
                .containsExactly("trace-boundary-flow", "--entrypoint", "E", "--max-depth", "5");
    }

    @Test
    void traceTableEmitsTraceBoundaryFlow() {
        assertThat(argv("(trace :table obs_table :depth 5)"))
                .containsExactly("trace-boundary-flow", "--table", "obs_table", "--max-depth", "5");
    }

    @Test
    void traceBothEntrypointAndTableIsAmbiguous() {
        assertThatThrownBy(() -> argv("(trace :entrypoint E :table T)"))
                .isInstanceOf(SExprParseException.class)
                .extracting(ex -> ((SExprParseException) ex).parseError().error())
                .isEqualTo("ambiguous_trace");
    }

    // Feature 189 REWRITE (was validateBareEmitsValidateRefactoring): a bare `(validate X)` no longer
    // compiles to a dead-end argv — it is the structured compile-time `missing_key` (FR-003, no dispatch).
    @Test
    void validateBareIsMissingKey() {
        assertThatThrownBy(() -> argv("(validate PSImpl#save)"))
                .isInstanceOf(SExprParseException.class)
                .extracting(ex -> ((SExprParseException) ex).parseError())
                .isEqualTo(new ParseError("missing_key", 2,
                        "add `:intent <rename|delete|signature-change|move>` — required for `validate`"));
    }

    // Feature 189 REWRITE (was validateWithIntentIsUnsupportedInCli): `:intent` now maps to the REQUIRED
    // --change-type flag (FR-001/FR-002) — the argv golden.
    @Test
    void validateWithIntentEmitsChangeType() {
        assertThat(argv("(validate PSImpl#save :intent rename)"))
                .containsExactly("validate-refactoring", "PSImpl#save", "--change-type", "rename");
    }

    @Test
    void validateMapsAllFourChangeTypeValues() {
        for (String value : new String[]{"rename", "delete", "signature-change", "move"}) {
            assertThat(argv("(validate PSImpl#save :intent " + value + ")"))
                    .as(value)
                    .containsExactly("validate-refactoring", "PSImpl#save", "--change-type", value);
        }
    }

    @Test
    void validateBacktickQuotedIntentCompilesIdenticallyToBareAtom() {
        assertThat(argv("(validate PSImpl#save :intent `rename`)"))
                .containsExactly("validate-refactoring", "PSImpl#save", "--change-type", "rename");
    }

    @Test
    void validateMultiTokenBacktickIntentStaysOneArgvElement() {
        // Delegated verbatim (FR-004): the core, not the compiler, judges the value.
        assertThat(argv("(validate PSImpl#save :intent `a b`)"))
                .containsExactly("validate-refactoring", "PSImpl#save", "--change-type", "a b");
    }

    @Test
    void validateUnknownIntentValueIsDelegatedNotRejected() {
        // FR-004: no closed-set check in the compiler; `frobnicate` reaches the core's
        // validation.unsupported_change_type envelope (byte-parity asserted in QCommandParityTest).
        assertThat(argv("(validate PSImpl#save :intent frobnicate)"))
                .containsExactly("validate-refactoring", "PSImpl#save", "--change-type", "frobnicate");
    }

    @Test
    void validateCasedIntentValuePassesVerbatim() {
        // No case-folding (FR-004); case sensitivity is the core's call.
        assertThat(argv("(validate PSImpl#save :intent Rename)"))
                .containsExactly("validate-refactoring", "PSImpl#save", "--change-type", "Rename");
    }

    @Test
    void validateEmptyBacktickIntentIsMissingValueAtTheValueCol() {
        // C1: an empty backtick string IS a present STRING token, so the parser's missing_value does not
        // fire — the COMPILER must catch it or `--change-type ""` reaches the runtime USAGE error (SC-002).
        assertThatThrownBy(() -> argv("(validate X :intent ``)"))
                .isInstanceOf(SExprParseException.class)
                .extracting(ex -> ((SExprParseException) ex).parseError())
                .isEqualTo(new ParseError("missing_value", 21,
                        "supply a non-blank value after `:intent`: rename|delete|signature-change|move"));
    }

    @Test
    void validateWhitespaceOnlyBacktickIntentIsMissingValueAtTheValueCol() {
        assertThatThrownBy(() -> argv("(validate X :intent `  `)"))
                .isInstanceOf(SExprParseException.class)
                .extracting(ex -> ((SExprParseException) ex).parseError())
                .isEqualTo(new ParseError("missing_value", 21,
                        "supply a non-blank value after `:intent`: rename|delete|signature-change|move"));
    }

    @Test
    void testsForEmitsRecommendTests() {
        assertThat(argv("(tests-for PSImpl#save)"))
                .containsExactly("recommend-tests", "PSImpl#save");
    }

    @Test
    void riskWithTargetEmitsRiskWithProjectRoot() {
        assertThat(argv("(risk PSImpl#save :projectRoot `/srv/openmrs`)"))
                .containsExactly("risk", "PSImpl#save", "--project-root", "/srv/openmrs");
        assertThat(argv("(risk PSImpl#save)")).containsExactly("risk", "PSImpl#save");
    }

    @Test
    void riskTargetlessProjectRootIsUnsupportedInCli() {
        assertThatThrownBy(() -> argv("(risk :projectRoot `/srv/openmrs`)"))
                .isInstanceOf(SExprParseException.class)
                .extracting(ex -> ((SExprParseException) ex).parseError().error())
                .isEqualTo("unsupported_in_cli");
    }

    @Test
    void riskWithNeitherTargetNorKeyIsMissingTarget() {
        assertThatThrownBy(() -> argv("(risk)"))
                .isInstanceOf(SExprParseException.class)
                .extracting(ex -> ((SExprParseException) ex).parseError().error())
                .isEqualTo("missing_target");
    }

    @Test
    void explainEmitsExplainWithOptionalToAndFormat() {
        assertThat(argv("(explain A)")).containsExactly("explain", "A");
        assertThat(argv("(explain A B :format json)")).containsExactly("explain", "A", "B", "--format", "json");
    }

    @Test
    void explainWithUnsupportedKeysIsUnsupportedInCli() {
        for (String form : new String[]{
                "(explain A :action inspect)",
                "(explain A :projectRoot `/srv`)", "(explain A :force true)", "(explain A :verbose true)"}) {
            assertThatThrownBy(() -> argv(form))
                    .as(form)
                    .isInstanceOf(SExprParseException.class)
                    .extracting(ex -> ((SExprParseException) ex).parseError().error())
                    .isEqualTo("unsupported_in_cli");
        }
    }

    @Test
    void commandEqualsArgvZero() {
        CompiledInvocation inv = compiled("(find X :kind java.class)");
        assertThat(inv.command()).isEqualTo("search");
        assertThat(inv.argv()[0]).isEqualTo("search");
    }
}
