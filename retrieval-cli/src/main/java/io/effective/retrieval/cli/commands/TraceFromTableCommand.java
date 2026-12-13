package io.effective.retrieval.cli.commands;

import io.effective.retrieval.core.api.model.RetrievalControls;
import java.util.Set;

/**
 * Feature 169 — the {@code trace-from-table} CLI command inputs (cli-contract.md). Builds the shared
 * {@link RetrievalControls} consumed by the same {@code RetrievalService.traceFromTable} service path as
 * the MCP twin (FR-015/SC-005).
 */
public record TraceFromTableCommand(
        String tableName,
        int maxDepth,
        int maxResults,
        String cursor
) {
    public RetrievalControls controls() {
        RetrievalControls defaults = RetrievalControls.defaults();
        return new RetrievalControls(defaults.minScore(), maxResults, defaults.maxResponseSize(),
                defaults.maxHops(), maxDepth, defaults.bm25MaxCandidates(), defaults.includeLowConfidence(),
                Set.of(), Set.of());
    }
}
