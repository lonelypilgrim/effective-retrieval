package io.effective.retrieval.cli.sexpr;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.CliTestFixture;
import io.effective.retrieval.cli.CliTestFixture.Invocation;
import org.junit.jupiter.api.Test;

/**
 * Feature 184 (T011/US1, SC-001): THE gate. For each of the 8 ops, the {@code q '(op …)'} form and the
 * equivalent direct CLI invocation produce byte-identical stdout AND the same exit code against the same
 * (deterministic, filesystem-free) {@link CliTestFixture} stub facade — because {@code q} re-dispatches
 * the compiled argv through the SAME {@code JavaRetrievalCli.execute} entrypoint.
 */
class QCommandParityTest {

    private static Invocation direct(String... argv) {
        return CliTestFixture.run(CliTestFixture.facade(), argv);
    }

    private static Invocation viaQ(String expr) {
        return CliTestFixture.run(CliTestFixture.facade(), "q", expr);
    }

    private static void assertParity(String expr, String... directArgv) {
        Invocation q = viaQ(expr);
        Invocation cli = direct(directArgv);
        assertThat(q.stdout()).as("stdout parity for " + expr).isEqualTo(cli.stdout());
        assertThat(q.exitCode()).as("exit-code parity for " + expr).isEqualTo(cli.exitCode());
    }

    @Test
    void findParity() {
        assertParity("(find " + CliTestFixture.KNOWN_ARTIFACT_ID + " :kind java.class)",
                "search", CliTestFixture.KNOWN_ARTIFACT_ID, "--kind", "java.class");
    }

    @Test
    void relatedParity() {
        assertParity("(related " + CliTestFixture.KNOWN_ARTIFACT_ID + " :depth 2)",
                "impact", CliTestFixture.KNOWN_ARTIFACT_ID, "--max-depth", "2");
    }

    @Test
    void changePacketParity() {
        assertParity("(change-packet " + CliTestFixture.KNOWN_ARTIFACT_ID + " :budget 4096)",
                "fix-context", CliTestFixture.KNOWN_ARTIFACT_ID, "--token-budget", "4096");
    }

    @Test
    void traceTraverseFormParity() {
        assertParity("(trace " + CliTestFixture.KNOWN_SOURCE_ID + " :to " + CliTestFixture.KNOWN_TARGET_ID
                        + " :depth 6)",
                "traverse", CliTestFixture.KNOWN_SOURCE_ID, CliTestFixture.KNOWN_TARGET_ID, "--max-depth", "6");
    }

    @Test
    void traceBoundaryFormParity() {
        assertParity("(trace :entrypoint " + CliTestFixture.KNOWN_SOURCE_ID + " :depth 4)",
                "trace-boundary-flow", "--entrypoint", CliTestFixture.KNOWN_SOURCE_ID, "--max-depth", "4");
    }

    @Test
    void validateWithIntentParity() {
        assertParity("(validate " + CliTestFixture.KNOWN_ARTIFACT_ID + " :intent rename)",
                "validate-refactoring", CliTestFixture.KNOWN_ARTIFACT_ID, "--change-type", "rename");
    }

    @Test
    void validateParityHoldsForAllFourChangeTypeValues() {
        for (String value : new String[]{"rename", "delete", "signature-change", "move"}) {
            assertParity("(validate " + CliTestFixture.KNOWN_ARTIFACT_ID + " :intent " + value + ")",
                    "validate-refactoring", CliTestFixture.KNOWN_ARTIFACT_ID, "--change-type", value);
        }
    }

    @Test
    void validateUnknownChangeTypeValueIsDelegatedWithParity() {
        // FR-004: the compiler does not gate the value; the core's structured
        // validation.unsupported_change_type envelope round-trips byte-identically (never USAGE).
        assertParity("(validate " + CliTestFixture.KNOWN_ARTIFACT_ID + " :intent frobnicate)",
                "validate-refactoring", CliTestFixture.KNOWN_ARTIFACT_ID, "--change-type", "frobnicate");
    }

    @Test
    void validateCasedChangeTypeValueIsDelegatedWithParity() {
        assertParity("(validate " + CliTestFixture.KNOWN_ARTIFACT_ID + " :intent Rename)",
                "validate-refactoring", CliTestFixture.KNOWN_ARTIFACT_ID, "--change-type", "Rename");
    }

    // Feature 189 REWRITE (was validateBareParity, which pinned the OLD dead-end: bare `(validate X)`
    // byte-identical to the bare command's runtime USAGE failure). The two surfaces now DIVERGE by design:
    // the q form is a structured compile-time missing_key (SC-002 — the runtime "Missing required option"
    // USAGE error is unreachable via the DSL), while the direct CLI keeps its own USAGE contract.
    @Test
    void validateBareDivergesByDesignStructuredCompileErrorVsCliUsage() {
        Invocation q = viaQ("(validate " + CliTestFixture.KNOWN_ARTIFACT_ID + ")");
        assertThat(q.exitCode()).isEqualTo(2);
        // q's default format is JSON → the strict {error, at, suggestion} envelope on stdout.
        assertThat(q.stdout()).isEqualTo("{\"error\":\"missing_key\",\"at\":2,\"suggestion\":"
                + "\"add `:intent <rename|delete|signature-change|move>` — required for `validate`\"}\n");
        assertThat(q.stderr()).doesNotContain("Missing required option");

        Invocation cli = direct("validate-refactoring", CliTestFixture.KNOWN_ARTIFACT_ID);
        assertThat(cli.exitCode()).isEqualTo(2);
        assertThat(cli.stderr()).contains("Missing required option: --change-type");
    }

    @Test
    void testsForParity() {
        assertParity("(tests-for " + CliTestFixture.KNOWN_ARTIFACT_ID + ")",
                "recommend-tests", CliTestFixture.KNOWN_ARTIFACT_ID);
    }

    @Test
    void riskParity() {
        assertParity("(risk " + CliTestFixture.KNOWN_ARTIFACT_ID + ")",
                "risk", CliTestFixture.KNOWN_ARTIFACT_ID);
    }

    @Test
    void explainParity() {
        assertParity("(explain " + CliTestFixture.KNOWN_SOURCE_ID + ")",
                "explain", CliTestFixture.KNOWN_SOURCE_ID);
    }
}
