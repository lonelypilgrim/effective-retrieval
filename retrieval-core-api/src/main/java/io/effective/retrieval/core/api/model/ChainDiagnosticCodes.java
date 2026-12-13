package io.effective.retrieval.core.api.model;

/**
 * Closed shared diagnostic-code namespace for core-owned chain-traversal
 * failures introduced by feature 060.
 *
 * <p>Plugins may not introduce new {@code chain.*} codes without amending core API.
 */
public final class ChainDiagnosticCodes {
    public static final String GENERATION_DRIFT = "chain.generation_drift";

    private ChainDiagnosticCodes() {
    }
}
