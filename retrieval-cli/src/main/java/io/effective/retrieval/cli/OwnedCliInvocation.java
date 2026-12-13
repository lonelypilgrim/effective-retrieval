package io.effective.retrieval.cli;

import java.io.PrintStream;

/** One CLI invocation that takes ownership of its facade, including usage and failure paths. */
public final class OwnedCliInvocation {
    private OwnedCliInvocation() {
    }

    /**
     * Transfers ownership of a non-null facade and closes it before returning or unwinding.
     * Use {@link JavaRetrievalCli#execute} when the caller retains ownership for reuse.
     */
    public static int execute(String[] args, RetrievalCliFacade facade, PrintStream out, PrintStream err) {
        try {
            return JavaRetrievalCli.execute(args, facade, out, err);
        } finally {
            if (facade != null) {
                try {
                    facade.close();
                } catch (RuntimeException ignored) {
                    // A cleanup failure must not mask the dispatch result or primary exception.
                }
            }
        }
    }
}
