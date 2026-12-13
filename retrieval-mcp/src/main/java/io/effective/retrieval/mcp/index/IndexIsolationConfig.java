package io.effective.retrieval.mcp.index;

import java.io.PrintStream;
import java.util.List;
import java.util.function.Function;

/**
 * Feature 532 (plan D1, FR-002, FR-003a, FR-011): the three server-process settings, read once where production
 * builds its gateway. No tool argument reaches them.
 *
 * @param execution      {@code ER_INDEX_ISOLATION}: {@code off} (trimmed, any case) runs in process; anything else
 *                       runs a child
 * @param javaOptions    {@code ER_INDEX_JAVA_OPTS}, split on whitespace, passed to the child verbatim
 * @param timeoutSeconds {@code ER_INDEX_TIMEOUT_SECONDS}, a positive integer, default {@value #DEFAULT_TIMEOUT_SECONDS}
 */
public record IndexIsolationConfig(IndexExecution execution, List<String> javaOptions, int timeoutSeconds) {
    public static final String ISOLATION_ENV = "ER_INDEX_ISOLATION";
    public static final String JAVA_OPTS_ENV = "ER_INDEX_JAVA_OPTS";
    public static final String TIMEOUT_ENV = "ER_INDEX_TIMEOUT_SECONDS";
    public static final int DEFAULT_TIMEOUT_SECONDS = 7200;

    public IndexIsolationConfig {
        java.util.Objects.requireNonNull(execution, "execution");
        javaOptions = List.copyOf(javaOptions == null ? List.of() : javaOptions);
        if (timeoutSeconds <= 0) {
            throw new IllegalArgumentException("timeoutSeconds must be positive");
        }
    }

    /** Child mode, no operator options, the default budget. */
    public static IndexIsolationConfig childDefaults() {
        return new IndexIsolationConfig(IndexExecution.CHILD, List.of(), DEFAULT_TIMEOUT_SECONDS);
    }

    /** Reads the three settings once; an unusable value keeps its default and prints one line to {@code err}. */
    public static IndexIsolationConfig fromEnvironment(Function<String, String> environment, PrintStream err) {
        return new IndexIsolationConfig(execution(environment.apply(ISOLATION_ENV), err),
                javaOptions(environment.apply(JAVA_OPTS_ENV)), timeoutSeconds(environment.apply(TIMEOUT_ENV), err));
    }

    private static IndexExecution execution(String value, PrintStream err) {
        if (value == null) {
            return IndexExecution.CHILD;
        }
        String trimmed = value.trim();
        if (trimmed.equalsIgnoreCase("off")) {
            return IndexExecution.IN_PROCESS;
        }
        if (!trimmed.isEmpty() && !trimmed.equalsIgnoreCase("on")) {
            err.println("effective-retrieval: " + ISOLATION_ENV + "=" + value + " is not recognized; index isolation "
                    + "stays on (set it to \"off\" to disable)");
        }
        return IndexExecution.CHILD;
    }

    private static List<String> javaOptions(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        return List.of(value.trim().split("\\s+"));
    }

    private static int timeoutSeconds(String value, PrintStream err) {
        if (value == null) {
            return DEFAULT_TIMEOUT_SECONDS;
        }
        try {
            int parsed = Integer.parseInt(value.trim());
            if (parsed > 0) {
                return parsed;
            }
        } catch (NumberFormatException ex) {
            // falls through to the warning: out of int range or not a number
        }
        err.println("effective-retrieval: " + TIMEOUT_ENV + "=" + value + " is not a positive integer; using "
                + DEFAULT_TIMEOUT_SECONDS);
        return DEFAULT_TIMEOUT_SECONDS;
    }
}
