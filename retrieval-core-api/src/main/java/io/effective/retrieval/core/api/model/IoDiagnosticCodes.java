package io.effective.retrieval.core.api.model;

/**
 * Closed shared diagnostic-code namespace for core-owned I/O failures.
 * Plugins may not introduce new {@code io.*} codes without amending core API.
 */
public final class IoDiagnosticCodes {
    public static final String PARSE_FAILURE = "io.parse_failure";
    public static final String READ_FAILURE = "io.read_failure";

    private IoDiagnosticCodes() {
    }
}
