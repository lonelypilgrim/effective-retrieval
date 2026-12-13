package io.effective.retrieval.cli.sexpr;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.CliTestFixture;
import io.effective.retrieval.cli.CliTestFixture.Invocation;
import org.junit.jupiter.api.Test;

/**
 * Feature 184: end-to-end {@code q} dispatch for all 8 ops against the deterministic stub facade — each
 * well-formed S-expr re-dispatches to its command and returns success (exit 0) with non-empty stdout.
 * Complements the parity gate (which proves byte-identity) by exercising the full
 * tokenize→parse→validate→compile→re-dispatch path through {@code JavaRetrievalCli.execute}.
 */
class QCommandDispatchTest {

    private static final String A = CliTestFixture.KNOWN_ARTIFACT_ID;
    private static final String S = CliTestFixture.KNOWN_SOURCE_ID;
    private static final String T = CliTestFixture.KNOWN_TARGET_ID;

    private static Invocation q(String expr) {
        return CliTestFixture.run(CliTestFixture.facade(), "q", expr);
    }

    @Test
    void findDispatchesSuccessfully() {
        Invocation r = q("(find " + A + " :kind java.class)");
        assertThat(r.exitCode()).isZero();
        assertThat(r.stdout()).isNotEmpty();
    }

    @Test
    void relatedDispatchesSuccessfully() {
        assertThat(q("(related " + A + " :depth 2)").exitCode()).isZero();
    }

    @Test
    void changePacketDispatchesSuccessfully() {
        assertThat(q("(change-packet " + A + " :budget 4096)").exitCode()).isZero();
    }

    @Test
    void traceTraverseDispatchesSuccessfully() {
        assertThat(q("(trace " + S + " :to " + T + " :depth 6)").exitCode()).isZero();
    }

    @Test
    void traceBoundaryDispatchesSuccessfully() {
        assertThat(q("(trace :entrypoint " + S + ")").exitCode()).isZero();
    }

    @Test
    void testsForDispatchesSuccessfully() {
        assertThat(q("(tests-for " + A + ")").exitCode()).isZero();
    }

    @Test
    void riskDispatchesSuccessfully() {
        assertThat(q("(risk " + A + ")").exitCode()).isZero();
    }

    @Test
    void explainDispatchesSuccessfully() {
        assertThat(q("(explain " + S + ")").exitCode()).isZero();
        assertThat(q("(explain " + S + " " + T + ")").exitCode()).isZero();
    }

    @Test
    void validateWithIntentDispatchesSuccessfully() {
        // Feature 189 (FR-001): `:intent` carries the REQUIRED --change-type — validate joins the
        // dispatchable ops.
        assertThat(q("(validate " + A + " :intent rename)").exitCode()).isZero();
    }

    // Feature 189 REWRITE (was validateBareDispatchesThroughToTheCommandsOwnUsageError, which pinned the
    // now-illegal dead end: bare validate dispatching into the command's runtime USAGE failure). Inverse
    // contract: bare validate is a STRUCTURED compile-time missing_key — exit 2, NO dispatch, and the
    // command's own "Missing required option: --change-type" usage line is never reached (SC-002).
    @Test
    void validateBareIsAStructuredCompileErrorNotDispatched() {
        // q's default format is JSON → text-mode asserted via --format plain for the exact one-liner.
        Invocation r = CliTestFixture.run(CliTestFixture.facade(),
                "q", "--format", "plain", "(validate " + A + ")");
        assertThat(r.exitCode()).isEqualTo(2);
        assertThat(r.stderr()).isEqualTo("error: missing_key at 2: "
                + "add `:intent <rename|delete|signature-change|move>` — required for `validate`\n");
        assertThat(r.stderr()).doesNotContain("Missing required option");
        assertThat(r.stdout()).isEmpty();
    }

    @Test
    void validateBlankIntentIsAStructuredCompileErrorNotDispatched() {
        // Feature 189 (C1): an empty backtick value is a PRESENT string token — only the compiler-side
        // blank check keeps the runtime USAGE path unreachable.
        Invocation r = CliTestFixture.run(CliTestFixture.facade(),
                "q", "--format", "plain", "(validate " + A + " :intent ``)");
        assertThat(r.exitCode()).isEqualTo(2);
        assertThat(r.stderr()).startsWith("error: missing_value at ");
        assertThat(r.stderr()).contains("supply a non-blank value after `:intent`");
        assertThat(r.stderr()).doesNotContain("Missing required option");
        assertThat(r.stdout()).isEmpty();
    }
}
