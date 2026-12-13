package io.effective.retrieval.cli.sexpr;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.CliTestFixture;
import io.effective.retrieval.cli.CliTestFixture.Invocation;
import io.effective.retrieval.cli.CliTestFixture.StubFacade;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import org.junit.jupiter.api.Test;

/**
 * Feature 456 (FR-003/FR-004, US2): q accepts exactly one q-level option, {@code --format <value>}. Before
 * 456 every other {@code --} token was skipped, so {@code --verbose} and {@code --} ran silently,
 * {@code --format=plain} answered in JSON, and {@code --limit 5} turned its value into the expression and
 * failed as {@code trailing_input}. The rejection is argv-level, like 194's {@code --project-root} one:
 * stderr text and exit 2, with no new code in 184's closed S-expression error set.
 */
class QCommandUnknownOptionTest {

    private static final String A = CliTestFixture.KNOWN_ARTIFACT_ID;
    private static final String FIND = "(find " + A + ")";

    /** Counts the one facade call a {@code find} compiles to. Zero means nothing was dispatched. */
    private static final class CountingFacade extends StubFacade {
        int searches;

        @Override
        public AgentNavigationResponse<RankedResult> searchForAgent(
                String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
            searches++;
            return super.searchForAgent(query, kindFilter, moduleFilter, controls);
        }
    }

    private static void assertRejected(String expectedStderr, String... args) {
        CountingFacade facade = new CountingFacade();
        Invocation r = CliTestFixture.run(facade, args);
        String argv = String.join(" ", args);
        assertThat(r.exitCode()).as("exit for %s", argv).isEqualTo(2);
        assertThat(r.stderr()).as("stderr for %s", argv).isEqualTo(expectedStderr + "\n");
        assertThat(r.stdout()).as("stdout for %s", argv).isEmpty();
        assertThat(facade.searches).as("dispatches for %s", argv).isZero();
    }

    @Test
    void anUnknownValuelessFlagIsRejectedInsteadOfIgnored() {
        assertRejected("Unknown option: --verbose (command: q)", "q", "--verbose", FIND);
        assertRejected("Unknown option: --verbose (command: q)", "q", FIND, "--verbose");
    }

    @Test
    void anEqualsSpellingIsRejectedRatherThanAnsweredInTheDefaultFormat() {
        assertRejected("Unknown option: --format=plain (command: q)", "q", "--format=plain", "(fnd X)");
        assertRejected("Unknown option: --format=json (command: q)", "q", "--format=json", FIND);
    }

    @Test
    void aLiteralDoubleDashIsRejectedLikeEveryOtherCommandRejectsIt() {
        assertRejected("Unknown option: -- (command: q)", "q", "--", FIND);
    }

    @Test
    void aValueTakingFlagIsNamedRatherThanReportedAsTrailingInput() {
        assertRejected("Unknown option: --limit (command: q)", "q", "--limit", "5", FIND);
        assertRejected("Unknown option: --limit (command: q)", "q", FIND, "--limit", "5");
        assertRejected("Unknown option: --formt (command: q)", "q", "--formt", "plain", "(fnd X)");
    }

    @Test
    void aFormatWithoutAUsableValueIsAMissingValue() {
        assertRejected("Missing value for --format", "q", FIND, "--format");
        assertRejected("Missing value for --format", "q", "--format", "--verbose", FIND);
    }

    @Test
    void theProjectRootRejectionStillComesFirst() {
        // 194 rejects --project-root in execute() before q() runs; its message is pinned there.
        Invocation r = CliTestFixture.run(new CountingFacade(), "q", "--verbose", "--project-root", "/srv", FIND);
        assertThat(r.exitCode()).isEqualTo(2);
        assertThat(r.stderr()).contains("--project-root").doesNotContain("--verbose");
    }

    @Test
    void acceptedArgvIsUnchanged() {
        Invocation viaQ = CliTestFixture.run(CliTestFixture.facade(), "q", "--format", "json", FIND);
        Invocation direct = CliTestFixture.run(CliTestFixture.facade(), "search", A);
        assertThat(viaQ.exitCode()).isZero();
        assertThat(viaQ.stdout()).isEqualTo(direct.stdout());
        assertThat(viaQ.stderr()).isEmpty();

        Invocation flagAfter = CliTestFixture.run(CliTestFixture.facade(), "q", FIND, "--format", "plain");
        assertThat(flagAfter.exitCode()).isZero();
        assertThat(flagAfter.stdout()).isEqualTo(direct.stdout());

        Invocation plainError = CliTestFixture.run(CliTestFixture.facade(), "q", "--format", "plain", "(fnd X)");
        assertThat(plainError.stderr()).isEqualTo("error: unknown_op at 2: did you mean `find`?\n");

        // A repeated --format is accepted; the first value decides the error format (parseFormatEarly).
        Invocation duplicate = CliTestFixture.run(CliTestFixture.facade(), "q", "--format", "plain", "--format",
                "json", "(fnd X)");
        assertThat(duplicate.exitCode()).isEqualTo(2);
        assertThat(duplicate.stderr()).isEqualTo("error: unknown_op at 2: did you mean `find`?\n");

        Invocation plainEmpty = CliTestFixture.run(CliTestFixture.facade(), "q", "--format", "plain");
        assertThat(plainEmpty.exitCode()).isEqualTo(2);
        assertThat(plainEmpty.stdout()).isEmpty();
        assertThat(plainEmpty.stderr()).startsWith("error: empty_input");

        Invocation twoExpressions = CliTestFixture.run(CliTestFixture.facade(), "q", FIND, FIND);
        assertThat(twoExpressions.exitCode()).isEqualTo(2);
        assertThat(twoExpressions.stdout()).startsWith("{\"error\":\"trailing_input\"");

        Invocation none = CliTestFixture.run(CliTestFixture.facade(), "q", "--format", "json");
        assertThat(none.exitCode()).isEqualTo(2);
        assertThat(none.stdout()).startsWith("{\"error\":\"empty_input\"");
    }
}
