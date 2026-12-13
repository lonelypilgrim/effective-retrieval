package io.effective.retrieval.mcp.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Feature 532 (plan D8): maps a reaped child to "honour its result" or exactly one {@link ChildCause}. Pure: no
 * clock, no file, no process.
 */
public final class ChildOutcomeClassifier {
    public static final String PRODUCER = "index-child-launcher";
    /** The status {@code -XX:+ExitOnOutOfMemoryError} exits with; {@code IndexChildMain} never uses it. */
    static final int EXIT_ON_OUT_OF_MEMORY = 3;
    /** A JVM killed by signal {@code n} is reaped with status {@code 128 + n}. */
    static final int SIGNAL_BASE = 128;

    private ChildOutcomeClassifier() {
    }

    /** Empty when a readable result exists (rule 1); otherwise the first matching cause. */
    public static Optional<ChildCause> classify(ChildExit exit) {
        if (exit.result().state() == IndexChildResult.Read.State.READABLE) {
            return Optional.empty();
        }
        if (!exit.launched()) {
            return Optional.of(ChildCause.LAUNCH_FAILED);
        }
        if (exit.timedOut()) {
            return Optional.of(ChildCause.TIMED_OUT);
        }
        if (exit.oomMarker() || exit.exitStatus() == EXIT_ON_OUT_OF_MEMORY) {
            return Optional.of(ChildCause.OUT_OF_MEMORY);
        }
        if (exit.exitStatus() > SIGNAL_BASE && !exit.serverDestroyed()) {
            return Optional.of(ChildCause.KILLED);
        }
        if (exit.exitStatus() != 0) {
            return Optional.of(ChildCause.EXIT_NONZERO);
        }
        return Optional.of(ChildCause.RESULT_UNREADABLE);
    }

    /** The single ERROR diagnostic for {@code cause}, carrying every {@code details} key. */
    public static Diagnostic diagnostic(ChildCause cause, ChildExit exit, String generationId) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put(IndexDiagnosticCodes.CHILD_DETAIL_CAUSE, cause.cause());
        details.put(IndexDiagnosticCodes.CHILD_DETAIL_EXIT_STATUS, exit.exitStatus());
        details.put(IndexDiagnosticCodes.CHILD_DETAIL_SIGNAL, signal(exit.exitStatus()));
        details.put(IndexDiagnosticCodes.CHILD_DETAIL_ELAPSED_MILLIS, exit.elapsedMillis());
        details.put(IndexDiagnosticCodes.CHILD_DETAIL_TIMEOUT_SECONDS, exit.timeoutSeconds());
        details.put(IndexDiagnosticCodes.CHILD_DETAIL_MAX_HEAP, exit.childMaxHeap().toDetails());
        details.put(IndexDiagnosticCodes.CHILD_DETAIL_LOG, exit.childLog());
        details.put(IndexDiagnosticCodes.CHILD_DETAIL_EXECUTION_MODE, "child");
        return new Diagnostic(cause.code(), DiagnosticSeverity.ERROR, message(cause, exit), List.of(), null,
                List.of(), cause.recommendedAction(),
                generationId == null || generationId.isBlank() ? "not-indexed" : generationId, PRODUCER, details);
    }

    private static int signal(int exitStatus) {
        return exitStatus > SIGNAL_BASE ? exitStatus - SIGNAL_BASE : 0;
    }

    private static String message(ChildCause cause, ChildExit exit) {
        String unchanged = "the served index is unchanged.";
        return switch (cause) {
            case LAUNCH_FAILED -> "The index child JVM could not be started (" + exit.launchFailure()
                    + "); the reindex did not run and " + unchanged;
            case TIMED_OUT -> "The index child JVM did not finish within its " + exit.timeoutSeconds()
                    + " s budget and was stopped; " + unchanged;
            case OUT_OF_MEMORY -> "The index child JVM ran out of memory (maximum heap " + exit.childMaxHeap().bytes()
                    + " bytes, " + exit.childMaxHeap().origin() + "); " + unchanged;
            case KILLED -> "The index child JVM was killed by signal " + signal(exit.exitStatus()) + "; " + unchanged;
            case EXIT_NONZERO -> "The index child JVM exited with status " + exit.exitStatus() + " without a result; "
                    + unchanged;
            case RESULT_UNREADABLE -> "The index child JVM exited without a readable result; " + unchanged;
        };
    }
}
