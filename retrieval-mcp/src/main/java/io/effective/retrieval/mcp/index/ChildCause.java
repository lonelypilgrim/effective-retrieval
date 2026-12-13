package io.effective.retrieval.mcp.index;

import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;

/**
 * Feature 532 (plan D8, contract table): the six ways a child can end without a readable result, in the order the
 * classifier tests them. Each carries its diagnostic code, its {@code details.cause} key and its remedy. No remedy
 * suggests the opt-out.
 */
public enum ChildCause {
    LAUNCH_FAILED(IndexDiagnosticCodes.CHILD_LAUNCH_FAILED, "launch_failed",
            "Check that the server's <java.home>/bin/java and every entry of its class path are reachable; "
                    + "the reindex did not run."),
    TIMED_OUT(IndexDiagnosticCodes.CHILD_TIMED_OUT, "timed_out",
            "Raise ER_INDEX_TIMEOUT_SECONDS in the server's environment, or narrow the project, then reindex."),
    OUT_OF_MEMORY(IndexDiagnosticCodes.CHILD_OUT_OF_MEMORY, "out_of_memory",
            "Raise the child heap with ER_INDEX_JAVA_OPTS in the server's environment (for example -Xmx8g), "
                    + "then reindex."),
    KILLED(IndexDiagnosticCodes.CHILD_KILLED, "killed",
            "Signal 9 often means the kernel OOM killer: lower the child heap or free memory; otherwise find "
                    + "the sender, then reindex."),
    EXIT_NONZERO(IndexDiagnosticCodes.CHILD_EXIT_NONZERO, "exit_nonzero",
            "Read the child log named in details.childLog, then reindex."),
    RESULT_UNREADABLE(IndexDiagnosticCodes.CHILD_RESULT_UNREADABLE, "result_unreadable",
            "Read the child log named in details.childLog, then reindex.");

    private final String code;
    private final String cause;
    private final String recommendedAction;

    ChildCause(String code, String cause, String recommendedAction) {
        this.code = code;
        this.cause = cause;
        this.recommendedAction = recommendedAction;
    }

    public String code() {
        return code;
    }

    /** The {@code details.cause} value. */
    public String cause() {
        return cause;
    }

    public String recommendedAction() {
        return recommendedAction;
    }
}
