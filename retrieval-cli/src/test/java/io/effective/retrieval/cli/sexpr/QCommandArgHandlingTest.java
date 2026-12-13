package io.effective.retrieval.cli.sexpr;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.CliTestFixture;
import io.effective.retrieval.cli.CliTestFixture.Invocation;
import org.junit.jupiter.api.Test;

/**
 * Feature 184: the {@code q} command's own argument handling — exactly one S-expr positional, the
 * q-level {@code --format} flag read independently of the inner {@code :format}, and a deterministic
 * JSON error envelope.
 */
class QCommandArgHandlingTest {

    private static final String A = CliTestFixture.KNOWN_ARTIFACT_ID;

    private static Invocation run(String... args) {
        return CliTestFixture.run(CliTestFixture.facade(), args);
    }

    @Test
    void twoSExprArgumentsAreTrailingInput() {
        Invocation r = run("q", "--format", "json", "(find " + A + ")", "(find " + A + ")");
        assertThat(r.exitCode()).isEqualTo(2);
        assertThat(r.stdout()).contains("\"error\":\"trailing_input\"");
    }

    @Test
    void jsonEnvelopeIsByteDeterministicAcrossRuns() {
        Invocation first = run("q", "--format", "json", "(fnd X)");
        Invocation second = run("q", "--format", "json", "(fnd X)");
        assertThat(first.stdout()).isEqualTo(second.stdout());
        assertThat(first.stdout()).isEqualTo(
                "{\"error\":\"unknown_op\",\"at\":2,\"suggestion\":\"did you mean `find`?\"}\n");
    }

    @Test
    void defaultFormatIsJsonWhenNoFormatFlagGiven() {
        // No q-level --format → default JSON envelope on error (matches the CLI's JSON-default convention).
        Invocation r = run("q", "(fnd X)");
        assertThat(r.exitCode()).isEqualTo(2);
        assertThat(r.stdout()).startsWith("{\"error\":\"unknown_op\"");
    }

    @Test
    void innerFormatKeyDoesNotChangeTheErrorEnvelopeFormat() {
        // The error envelope format is the q argv's --format, not the inner :format key.
        Invocation plain = run("q", "--format", "plain", "(fnd X :format json)");
        assertThat(plain.stdout()).isEmpty();
        assertThat(plain.stderr()).startsWith("error: unknown_op");
    }

    @Test
    void successfulInnerFormatStillFlowsToTheCompiledCommand() {
        // On success, the inner :format flows through to the compiled command (parity), independent of q.
        Invocation viaQ = run("q", "(find " + A + " :format plain)");
        Invocation direct = run("search", A, "--format", "plain");
        assertThat(viaQ.stdout()).isEqualTo(direct.stdout());
    }
}
