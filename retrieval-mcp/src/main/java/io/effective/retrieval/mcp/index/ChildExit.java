package io.effective.retrieval.mcp.index;

/**
 * Feature 532 (data model "ChildExit"): what the server observed about one child, after reaping it.
 *
 * @param launched        whether a process started
 * @param launchFailure   why none started (a fixed phrase, never a path), or {@code null}
 * @param timedOut        whether the budget expired before the child exited on its own
 * @param serverDestroyed whether the server signalled the child (budget expiry)
 * @param exitStatus      the reaped status; {@code -1} when no process started
 * @param elapsedMillis   from the start attempt to the reaping
 * @param oomMarker       whether the log's last 64 KiB contain {@code java.lang.OutOfMemoryError}
 * @param result          what the result file held
 * @param timeoutSeconds  the budget
 * @param childMaxHeap    the heap the launcher gave the child
 * @param childLog        the log path relative to the project root
 */
public record ChildExit(
        boolean launched,
        String launchFailure,
        boolean timedOut,
        boolean serverDestroyed,
        int exitStatus,
        long elapsedMillis,
        boolean oomMarker,
        IndexChildResult.Read result,
        int timeoutSeconds,
        ChildMaxHeap childMaxHeap,
        String childLog
) {
    public ChildExit {
        java.util.Objects.requireNonNull(result, "result");
        java.util.Objects.requireNonNull(childMaxHeap, "childMaxHeap");
        java.util.Objects.requireNonNull(childLog, "childLog");
    }
}
