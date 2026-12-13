package io.effective.retrieval.mcp.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.api.Test;

/**
 * Feature 532 (T004, plan D8, FR-004, FR-015, FR-018, SC-005): one row per classifier rule and per precedence pair.
 * The remedies are pinned verbatim here, not read back from the enum, so a reworded remedy is a visible change.
 */
class ChildOutcomeClassifierTest {
    private static final long GIB = 1024L * 1024 * 1024;
    private static final ChildMaxHeap HEAP = new ChildMaxHeap(4 * GIB, ChildMaxHeap.PERCENTAGE);
    private static final String LOG = ".effective-retrieval/index-child/index-job-0.log";
    private static final IndexChildResult COMPLETED = new IndexChildResult("index-job-0",
            IndexChildResult.Outcome.COMPLETED, "gen-1", "gen-1", List.of(), null, true);
    private static final IndexChildResult ATTEMPT_FAILED = new IndexChildResult("index-job-0",
            IndexChildResult.Outcome.ATTEMPT_FAILED, null, null, List.of(), null, false);

    static Stream<Arguments> rows() {
        IndexChildResult.Read none = IndexChildResult.Read.absent();
        IndexChildResult.Read garbage = IndexChildResult.Read.unreadable();
        IndexChildResult.Read done = IndexChildResult.Read.readable(COMPLETED);
        IndexChildResult.Read failed = IndexChildResult.Read.readable(ATTEMPT_FAILED);
        return Stream.of(
                // rule 2
                Arguments.of("not launched", exit(false, false, false, -1, false, none), ChildCause.LAUNCH_FAILED),
                // rule 3, whatever the status the reaping produced
                Arguments.of("timeout, exit 0", exit(true, true, true, 0, false, none), ChildCause.TIMED_OUT),
                Arguments.of("timeout, exit 1", exit(true, true, true, 1, false, none), ChildCause.TIMED_OUT),
                Arguments.of("timeout, exit 143", exit(true, true, true, 143, false, none), ChildCause.TIMED_OUT),
                Arguments.of("timeout beats OOM marker", exit(true, true, true, 3, true, none), ChildCause.TIMED_OUT),
                // rule 4
                Arguments.of("OOM marker, exit 3", exit(true, false, false, 3, true, none), ChildCause.OUT_OF_MEMORY),
                Arguments.of("OOM marker, exit 1", exit(true, false, false, 1, true, none), ChildCause.OUT_OF_MEMORY),
                Arguments.of("exit 3, no marker", exit(true, false, false, 3, false, none), ChildCause.OUT_OF_MEMORY),
                Arguments.of("OOM marker beats a signal", exit(true, false, false, 137, true, none),
                        ChildCause.OUT_OF_MEMORY),
                // rule 5
                Arguments.of("137 not sent by the server", exit(true, false, false, 137, false, none),
                        ChildCause.KILLED),
                // rule 6
                Arguments.of("137 sent by the server", exit(true, false, true, 137, false, none),
                        ChildCause.EXIT_NONZERO),
                Arguments.of("exit 7", exit(true, false, false, 7, false, none), ChildCause.EXIT_NONZERO),
                Arguments.of("nonzero beats an unreadable result", exit(true, false, false, 7, false, garbage),
                        ChildCause.EXIT_NONZERO),
                // rule 7
                Arguments.of("exit 0, truncated result", exit(true, false, false, 0, false, garbage),
                        ChildCause.RESULT_UNREADABLE),
                Arguments.of("exit 0, no result", exit(true, false, false, 0, false, none),
                        ChildCause.RESULT_UNREADABLE),
                // rule 1 wins over everything
                Arguments.of("timeout with a COMPLETED result", exit(true, true, true, 143, false, done), null),
                Arguments.of("exit 0 with ATTEMPT_FAILED", exit(true, false, false, 0, false, failed), null),
                Arguments.of("OOM marker and exit 3 with a COMPLETED result", exit(true, false, false, 3, true, done),
                        null));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    void classifiesByTheFirstMatchingRule(String row, ChildExit exit, ChildCause expected) {
        assertThat(ChildOutcomeClassifier.classify(exit)).isEqualTo(Optional.ofNullable(expected));
    }

    @Test
    void outOfMemoryDiagnosticCarriesEveryDetailKeyAndItsRemedy() {
        ChildExit exit = exit(true, false, false, 3, true, IndexChildResult.Read.absent());

        Diagnostic d = ChildOutcomeClassifier.diagnostic(ChildCause.OUT_OF_MEMORY, exit, "gen-prior");

        assertThat(d.code()).isEqualTo("index.child_out_of_memory");
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.ERROR);
        assertThat(d.generationId()).isEqualTo("gen-prior");
        assertThat(d.producer()).isEqualTo("index-child-launcher");
        assertThat(d.message()).isEqualTo("The index child JVM ran out of memory (maximum heap 4294967296 bytes, "
                + "percentage:50); the served index is unchanged.");
        assertThat(d.recommendedAction()).isEqualTo("Raise the child heap with ER_INDEX_JAVA_OPTS in the server's "
                + "environment (for example -Xmx8g), then reindex.");
        Map<String, Object> heap = new LinkedHashMap<>();
        heap.put("bytes", 4 * GIB);
        heap.put("origin", "percentage:50");
        assertThat(d.details()).containsExactlyInAnyOrderEntriesOf(Map.of(
                "cause", "out_of_memory",
                "exitStatus", 3,
                "signal", 0,
                "elapsedMillis", 1234L,
                "timeoutSeconds", 7200,
                "childMaxHeap", heap,
                "childLog", LOG,
                "executionMode", "child"));
    }

    @Test
    void killedDiagnosticNamesTheSignalAndTheKernelHint() {
        ChildExit exit = exit(true, false, false, 137, false, IndexChildResult.Read.absent());

        Diagnostic d = ChildOutcomeClassifier.diagnostic(ChildCause.KILLED, exit, "gen-prior");

        assertThat(d.code()).isEqualTo("index.child_killed");
        assertThat(d.message()).isEqualTo("The index child JVM was killed by signal 9; the served index is unchanged.");
        assertThat(d.recommendedAction()).isEqualTo("Signal 9 often means the kernel OOM killer: lower the child heap "
                + "or free memory; otherwise find the sender, then reindex.");
        assertThat(d.details()).containsEntry("signal", 9).containsEntry("exitStatus", 137)
                .containsEntry("cause", "killed");
    }

    @Test
    void launchFailedDiagnosticHasNoExitStatusAndSaysTheReindexDidNotRun() {
        ChildExit exit = new ChildExit(false, "the java binary is not an executable file", false, false, -1, 5L,
                false, IndexChildResult.Read.absent(), 7200, HEAP, LOG);

        Diagnostic d = ChildOutcomeClassifier.diagnostic(ChildCause.LAUNCH_FAILED, exit, "not-indexed");

        assertThat(d.message()).isEqualTo("The index child JVM could not be started (the java binary is not an "
                + "executable file); the reindex did not run and the served index is unchanged.");
        assertThat(d.recommendedAction()).isEqualTo("Check that the server's <java.home>/bin/java and every entry "
                + "of its class path are reachable; the reindex did not run.");
        assertThat(d.details()).containsEntry("exitStatus", -1).containsEntry("signal", 0)
                .containsEntry("cause", "launch_failed").containsEntry("elapsedMillis", 5L);
    }

    @Test
    void remainingCausesHaveTheirExactMessagesAndRemedies() {
        IndexChildResult.Read none = IndexChildResult.Read.absent();
        assertThat(ChildOutcomeClassifier.diagnostic(ChildCause.TIMED_OUT, exit(true, true, true, 143, false, none),
                "g")).extracting(Diagnostic::code, Diagnostic::message, Diagnostic::recommendedAction)
                .containsExactly("index.child_timed_out", "The index child JVM did not finish within its 7200 s "
                        + "budget and was stopped; the served index is unchanged.", "Raise ER_INDEX_TIMEOUT_SECONDS "
                        + "in the server's environment, or narrow the project, then reindex.");
        assertThat(ChildOutcomeClassifier.diagnostic(ChildCause.EXIT_NONZERO, exit(true, false, false, 7, false, none),
                "g")).extracting(Diagnostic::code, Diagnostic::message, Diagnostic::recommendedAction)
                .containsExactly("index.child_exit_nonzero", "The index child JVM exited with status 7 without a "
                        + "result; the served index is unchanged.",
                        "Read the child log named in details.childLog, then reindex.");
        assertThat(ChildOutcomeClassifier.diagnostic(ChildCause.RESULT_UNREADABLE,
                exit(true, false, false, 0, false, IndexChildResult.Read.unreadable()), "g"))
                .extracting(Diagnostic::code, Diagnostic::message, Diagnostic::recommendedAction)
                .containsExactly("index.child_result_unreadable", "The index child JVM exited without a readable "
                        + "result; the served index is unchanged.",
                        "Read the child log named in details.childLog, then reindex.");
    }

    @Test
    void noRemedySuggestsTheOptOut() {
        for (ChildCause cause : ChildCause.values()) {
            Diagnostic d = ChildOutcomeClassifier.diagnostic(cause,
                    exit(true, false, false, 7, false, IndexChildResult.Read.absent()), "g");
            assertThat(d.recommendedAction()).as(cause.name()).doesNotContain("ER_INDEX_ISOLATION");
            assertThat(d.message()).as(cause.name()).doesNotContain("ER_INDEX_ISOLATION");
            assertThat(d.severity()).as(cause.name()).isEqualTo(DiagnosticSeverity.ERROR);
            assertThat(d.details().keySet()).as(cause.name()).containsExactlyInAnyOrder("cause", "exitStatus",
                    "signal", "elapsedMillis", "timeoutSeconds", "childMaxHeap", "childLog", "executionMode");
        }
    }

    private static ChildExit exit(boolean launched, boolean timedOut, boolean serverDestroyed, int status,
            boolean oomMarker, IndexChildResult.Read result) {
        return new ChildExit(launched, launched ? null : "the java binary is not an executable file", timedOut,
                serverDestroyed, status, 1234L, oomMarker, result, 7200, HEAP, LOG);
    }
}
