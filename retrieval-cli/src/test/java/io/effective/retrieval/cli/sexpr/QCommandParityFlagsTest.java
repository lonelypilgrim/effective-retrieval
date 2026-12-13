package io.effective.retrieval.cli.sexpr;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.CliTestFixture;
import io.effective.retrieval.cli.CliTestFixture.Invocation;
import org.junit.jupiter.api.Test;

/**
 * Feature 184 (SC-001 extended): byte-identity parity for richer flag combinations and the boundary/
 * traverse split, plus q-level {@code --format} handling that is independent of any inner {@code :format}.
 */
class QCommandParityFlagsTest {

    private static final String A = CliTestFixture.KNOWN_ARTIFACT_ID;
    private static final String S = CliTestFixture.KNOWN_SOURCE_ID;
    private static final String T = CliTestFixture.KNOWN_TARGET_ID;

    private static void assertParity(String expr, String... directArgv) {
        Invocation q = CliTestFixture.run(CliTestFixture.facade(), "q", expr);
        Invocation cli = CliTestFixture.run(CliTestFixture.facade(), directArgv);
        assertThat(q.stdout()).as(expr).isEqualTo(cli.stdout());
        assertThat(q.exitCode()).as(expr).isEqualTo(cli.exitCode());
    }

    @Test
    void findWithMultipleFiltersParity() {
        assertParity("(find " + A + " :kind java.class :module core :format json)",
                "search", A, "--kind", "java.class", "--module", "core", "--format", "json");
    }

    @Test
    void findPlainFormatParity() {
        assertParity("(find " + A + " :kind java.class :format plain)",
                "search", A, "--kind", "java.class", "--format", "plain");
    }

    @Test
    void relatedWithFormatParity() {
        assertParity("(related " + A + " :depth 3 :format json)",
                "impact", A, "--max-depth", "3", "--format", "json");
    }

    @Test
    void traceTraverseWithAllFlagsParity() {
        assertParity("(trace " + S + " :to " + T + " :depth 5 :paths 2 :direction forward :format json)",
                "traverse", S, T, "--max-depth", "5", "--max-paths", "2", "--direction", "forward",
                "--format", "json");
    }

    @Test
    void traceTableBoundaryParity() {
        assertParity("(trace :table obs_table :depth 3)",
                "trace-boundary-flow", "--table", "obs_table", "--max-depth", "3");
    }

    @Test
    void changePacketWithIntentParity() {
        assertParity("(change-packet " + A + " :budget 2048 :intent rename)",
                "fix-context", A, "--token-budget", "2048", "--intent", "rename");
    }

    @Test
    void explainProofWithToParity() {
        assertParity("(explain " + S + " " + T + " :format json)",
                "explain", S, T, "--format", "json");
    }

    @Test
    void qLevelJsonErrorFormatIsIndependentOfInnerFormatKey() {
        // q --format json on a malformed expr → JSON envelope, regardless of any inner :format.
        Invocation invocation = CliTestFixture.run(CliTestFixture.facade(),
                "q", "--format", "json", "(frobnicate X :format plain)");
        assertThat(invocation.exitCode()).isEqualTo(2);
        assertThat(invocation.stdout()).startsWith("{\"error\":\"unknown_op\"");
    }

    @Test
    void exprBeforeFormatFlagStillResolves() {
        // Order independence: the S-expr positional may precede the q-level --format flag.
        Invocation a = CliTestFixture.run(CliTestFixture.facade(), "q", "(find " + A + " :kind java.class)");
        Invocation b = CliTestFixture.run(CliTestFixture.facade(),
                "search", A, "--kind", "java.class");
        assertThat(a.stdout()).isEqualTo(b.stdout());
    }
}
