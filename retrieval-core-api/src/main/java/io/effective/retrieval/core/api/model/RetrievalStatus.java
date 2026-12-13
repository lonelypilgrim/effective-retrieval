package io.effective.retrieval.core.api.model;

import java.time.Instant;
import java.util.List;

/**
 * The index-state object both surfaces render, so MCP and the CLI cannot drift.
 *
 * <p>Feature 345 added two components — {@code completeness} and {@code censusSummary}. They are
 * UNCONDITIONAL payload fields: present for every bound generation, independent of
 * {@code state == "SUCCEEDED"} and of whether a coverage verdict exists, and written as explicit
 * {@code null} keys rather than omitted (FR-022).
 *
 * <p>They must NOT inherit {@code validationSummary}'s lightweight-omit rule. {@code status()} passes
 * {@code null} for {@code validationSummary} on routine polls because building it loads the graph
 * snapshot — and that omission is exactly why feature 316's {@code ZERO_ARTIFACTS} instruction class
 * never fires, since {@code AgentInstructions.classify} returns {@code COUNT_UNKNOWN} before it can
 * reach the count. These two are cheap by construction: persisted scalars and bounded lists read from
 * the manifest the poll already loaded, with no snapshot load. Copying the omit onto them is the single
 * change that would silently delete feature 345 from the surface agents poll.
 */
public record RetrievalStatus(
        String artifactGenerationId,
        String graphGenerationId,
        String freshness,
        List<Diagnostic> diagnostics,
        String state,
        String projectRoot,
        String jobId,
        Instant requestedAt,
        Instant startedAt,
        Instant completedAt,
        Integer queuePosition,
        Long timeInStateSeconds,
        IndexingValidationSummary validationSummary,
        // Feature 345 (FR-019/FR-026): the completeness axis, reported separately from freshness and
        // never derived from it.
        Completeness completeness,
        // Feature 345 (FR-026): the bounded routine-poll projection of the coverage census.
        CensusSummary censusSummary
) {
    public RetrievalStatus(
            String artifactGenerationId,
            String graphGenerationId,
            String freshness,
            List<Diagnostic> diagnostics,
            IndexingValidationSummary validationSummary
    ) {
        this(artifactGenerationId, graphGenerationId, freshness, diagnostics, null, null, null, null, null, null,
                null, null, validationSummary);
    }

    public RetrievalStatus(
            String artifactGenerationId,
            String graphGenerationId,
            String freshness,
            List<Diagnostic> diagnostics
    ) {
        this(artifactGenerationId, graphGenerationId, freshness, diagnostics, null);
    }

    /**
     * Feature 345: the pre-345 canonical call shape (ending in {@code validationSummary}). The two
     * coverage components default to {@code null}, i.e. "not populated on this path yet" — which is
     * the honest reading everywhere it is currently used, because the population sites are the
     * {@code status()} returns and the post-index object, each of which passes them explicitly.
     */
    public RetrievalStatus(
            String artifactGenerationId,
            String graphGenerationId,
            String freshness,
            List<Diagnostic> diagnostics,
            String state,
            String projectRoot,
            String jobId,
            Instant requestedAt,
            Instant startedAt,
            Instant completedAt,
            Integer queuePosition,
            Long timeInStateSeconds,
            IndexingValidationSummary validationSummary
    ) {
        this(artifactGenerationId, graphGenerationId, freshness, diagnostics, state, projectRoot, jobId,
                requestedAt, startedAt, completedAt, queuePosition, timeInStateSeconds, validationSummary,
                null, null);
    }

    public RetrievalStatus {
        // List copy only. The two feature-345 components need no copy (both are deeply immutable
        // records) but must not be dropped here either — a compact constructor that re-assigned only
        // the components it recognised is how a rebuild silently discards what it did not enumerate.
        diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
    }

    /**
     * The MCP async-job path. Feature 345's components default to {@code null} here: an async job state
     * carries no census of its own, and while the job is {@code ACCEPTED} or {@code RUNNING} the
     * completeness axis is {@code UNKNOWN} by rule (FR-018/FR-023). The reconciliation against the
     * active on-disk manifest is where a terminal job's coverage fields are attached.
     */
    public static RetrievalStatus async(
            String state,
            String projectRoot,
            String jobId,
            String artifactGenerationId,
            String graphGenerationId,
            String freshness,
            Instant requestedAt,
            Instant startedAt,
            Instant completedAt,
            Integer queuePosition,
            long timeInStateSeconds,
            List<Diagnostic> diagnostics,
            IndexingValidationSummary validationSummary
    ) {
        return new RetrievalStatus(artifactGenerationId, graphGenerationId, freshness, diagnostics, state,
                projectRoot, jobId, requestedAt, startedAt, completedAt, queuePosition, timeInStateSeconds,
                validationSummary, null, null);
    }
}
