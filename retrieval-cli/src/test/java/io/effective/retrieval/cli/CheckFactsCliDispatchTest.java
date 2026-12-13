package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 321 (T039a) — the {@code check-facts} dispatch: how a claim gets from a command line into
 * the shared service, and what happens when it cannot.
 *
 * <p>{@code CheckFactsCommandTest} covers rendering and the exit code; this covers the layer above
 * it, which is where a caller's mistake has to become a usable message rather than a stack trace.
 * Every case here fails BEFORE the graph is consulted, so none of them needs a bound index — and
 * that is itself the contract: an input mistake must not be reported as an indexing problem.
 */
class CheckFactsCliDispatchTest {

    @Test
    void neitherAClaimsFileNorAnInlineClaimIsAUsageErrorThatNamesBothForms() {
        Invocation run = invoke("check-facts");
        assertThat(run.exit()).isEqualTo(2);
        assertThat(run.err())
                .describedAs("the message must name BOTH accepted forms — a caller who omitted the "
                        + "arguments does not know which one they wanted")
                .contains("--claims <file>")
                .contains("--predicate and --subject");
        assertThat(run.out()).isEmpty();
    }

    @Test
    void anInlineClaimMissingItsSubjectIsAUsageErrorNotAPartialClaim() {
        Invocation run = invoke("check-facts", "--predicate", "has-kind");
        assertThat(run.exit()).isEqualTo(2);
        assertThat(run.err()).contains("--predicate and --subject");
    }

    @Test
    void anUnknownPredicateOnTheInlineFormIsRejectedNamingTheAcceptedSet() {
        Invocation run = invoke("check-facts", "--predicate", "writes-to", "--subject", "app.Svc");
        assertThat(run.exit()).isEqualTo(2);
        assertThat(run.err())
                .contains("unknown predicate 'writes-to'")
                .describedAs("the CLI must surface the SAME closed-vocabulary diagnostic the tool "
                        + "produces, not a generic parse failure")
                .contains("has-kind")
                .contains("lives-in-layer");
    }

    @Test
    void aMissingClaimsFileIsReportedAsAFileProblemAndNotAsAnIndexProblem(@TempDir Path dir) {
        Invocation run = invoke("check-facts", "--claims", dir.resolve("absent.json").toString());
        assertThat(run.exit()).isEqualTo(2);
        assertThat(run.err())
                .describedAs("naming the real cause matters: 'not indexed' here would send the caller "
                        + "to re-index a project that is fine")
                .startsWith("cannot read --claims file:");
    }

    @Test
    void aClaimsFileThatIsNotJsonSaysSoRatherThanFailingObscurely(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("claims.json");
        Files.writeString(file, "predicate: has-kind\n", StandardCharsets.UTF_8);

        Invocation run = invoke("check-facts", "--claims", file.toString());
        assertThat(run.exit()).isEqualTo(2);
        assertThat(run.err()).contains("--claims file is not valid JSON");
    }

    @Test
    void aValidJsonFileOfTheWrongShapeIsAClaimGrammarErrorNotAJsonError(@TempDir Path dir)
            throws Exception {
        // Valid JSON, wrong structure. The two failures are genuinely different problems and the
        // caller fixes them in different places.
        Path file = dir.resolve("claims.json");
        Files.writeString(file, "{\"predicate\":\"has-kind\"}", StandardCharsets.UTF_8);

        Invocation run = invoke("check-facts", "--claims", file.toString());
        assertThat(run.exit()).isEqualTo(2);
        assertThat(run.err())
                .contains("'claims' must be an array of claim objects")
                .doesNotContain("not valid JSON");
    }

    @Test
    void projectRootIsRejectedBecauseThisCommandReadsTheBoundWorkspace() {
        Invocation run = invoke("check-facts", "--project-root", "/srv/x");
        assertThat(run.exit()).isEqualTo(2);
        assertThat(run.err()).startsWith("check-facts does not accept --project-root");
        assertThat(run.out()).isEmpty();
    }

    // ===== harness =====

    private record Invocation(int exit, String out, String err) {
    }

    private static Invocation invoke(String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int exit;
        try (PrintStream o = new PrintStream(out, true, StandardCharsets.UTF_8);
             PrintStream e = new PrintStream(err, true, StandardCharsets.UTF_8)) {
            exit = JavaRetrievalCli.execute(args, null, o, e);
        }
        return new Invocation(exit, out.toString(StandardCharsets.UTF_8),
                err.toString(StandardCharsets.UTF_8));
    }
}
